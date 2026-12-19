package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthAuditLogEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.SecurityPolicyEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.SecurityPolicyRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import com.ragpos.authentication_service.domain.model.UserStatus;
import com.ragpos.authentication_service.domain.service.IdentifierNormalizer;
import com.ragpos.authentication_service.domain.service.SecurityPolicyValidator;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Implements SYSTEM_ADMIN governance for tenants, security policies, and system audit logs.
 */
@Service
public class SystemAdminService implements SystemAdminUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final AuthSessionRepository authSessionRepository;
    private final SecurityPolicyRepository securityPolicyRepository;
    private final AuthAuditLogRepository authAuditLogRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;

    public SystemAdminService(
            TenantRepository tenantRepository,
            UserRepository userRepository,
            AuthSessionRepository authSessionRepository,
            SecurityPolicyRepository securityPolicyRepository,
            AuthAuditLogRepository authAuditLogRepository,
            EffectivePermissionResolver effectivePermissionResolver,
            SecurityPolicyProvider securityPolicyProvider,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport
    ) {
        this.tenantRepository = tenantRepository;
        this.userRepository = userRepository;
        this.authSessionRepository = authSessionRepository;
        this.securityPolicyRepository = securityPolicyRepository;
        this.authAuditLogRepository = authAuditLogRepository;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.securityPolicyProvider = securityPolicyProvider;
        this.authAuditLogger = authAuditLogger;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(readOnly = true)
    public List<TenantSummaryView> listTenants(String rawAccessToken, TenantStatus statusFilter, String search) {
        requireSystemPermission(rawAccessToken, "tenant.manage", "ADMIN_TENANT_LIST", Instant.now());
        List<TenantEntity> tenants = statusFilter == null
                ? tenantRepository.findAllByOrderByCreatedAtDesc()
                : tenantRepository.findByStatusOrderByCreatedAtDesc(statusFilter);
        String query = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        return tenants.stream()
                .filter(tenant -> matchesTenantSearch(tenant, query))
                .map(SystemAdminService::toTenantView)
                .toList();
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public TenantSummaryView updateTenant(UpdateTenantCommand command) {
        Instant now = Instant.now();
        UserEntity admin = requireSystemPermission(command.rawAccessToken(), "tenant.manage", "TENANT_UPDATE", now);
        TenantEntity tenant = findTenant(command.tenantId());

        if (command.businessName() != null) {
            String trimmed = command.businessName().trim();
            if (trimmed.isEmpty() || trimmed.length() > 200) {
                throw AuthException.badRequest("VALIDATION_ERROR", "Tên hộ kinh doanh không hợp lệ (1–200 ký tự).");
            }
            tenant.setBusinessName(trimmed);
        }
        if (command.phone() != null) {
            tenant.setPhone(IdentifierNormalizer.requireValidPhone(command.phone()));
        }
        if (command.address() != null) {
            String trimmed = command.address().trim();
            if (trimmed.isEmpty() || trimmed.length() > 500) {
                throw AuthException.badRequest("VALIDATION_ERROR", "Địa chỉ hộ kinh doanh không hợp lệ.");
            }
            tenant.setAddress(trimmed);
        }
        if (command.timeZone() != null) {
            String trimmed = command.timeZone().trim();
            if (trimmed.isEmpty() || trimmed.length() > 64) {
                throw AuthException.badRequest("VALIDATION_ERROR", "Múi giờ không hợp lệ.");
            }
            tenant.setTimeZone(trimmed);
        }
        if (command.currency() != null) {
            String trimmed = command.currency().trim().toUpperCase(Locale.ROOT);
            if (trimmed.length() != 3) {
                throw AuthException.badRequest("VALIDATION_ERROR", "Mã tiền tệ phải gồm đúng 3 ký tự (ví dụ: VND).");
            }
            tenant.setCurrency(trimmed);
        }
        if (command.clearServiceExpiresAt()) {
            tenant.setServiceExpiresAt(null);
        } else if (command.serviceExpiresAt() != null) {
            tenant.setServiceExpiresAt(command.serviceExpiresAt());
        }

        boolean expiredNow = tenant.getStatus() == TenantStatus.ACTIVE
                && tenant.getServiceExpiresAt() != null
                && !tenant.getServiceExpiresAt().isAfter(now);
        if (expiredNow) {
            tenant.setStatus(TenantStatus.EXPIRED);
            tenant.setAuthVersion(tenant.getAuthVersion() + 1);
            authSessionRepository.revokeAllActiveByTenantId(tenant.getTenantId(), now, "TENANT_EXPIRED");
        }

        TenantEntity saved = tenantRepository.save(tenant);
        authAuditLogger.logWithinTransaction(
                saved.getTenantId(),
                admin.getUserId(),
                null,
                "TENANT_UPDATE",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("status", saved.getStatus().name(), "authVersion", saved.getAuthVersion())
        );
        return toTenantView(saved);
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public TenantSummaryView approveTenant(String rawAccessToken, UUID tenantId, Instant serviceExpiresAt) {
        Instant now = Instant.now();
        UserEntity admin = requireSystemPermission(rawAccessToken, "tenant.manage", "TENANT_APPROVE", now);
        TenantEntity tenant = findTenant(tenantId);

        if (tenant.getStatus() != TenantStatus.PENDING) {
            throw AuthException.conflict("INVALID_TENANT_STATE", "Chỉ có thể phê duyệt hộ kinh doanh đang ở trạng thái PENDING.");
        }
        assertHasActiveOwner(tenant.getTenantId());
        if (serviceExpiresAt != null && !serviceExpiresAt.isAfter(now)) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Ngày hết hạn dịch vụ phải ở tương lai.");
        }

        tenant.setStatus(TenantStatus.ACTIVE);
        if (serviceExpiresAt != null) {
            tenant.setServiceExpiresAt(serviceExpiresAt);
        }
        TenantEntity saved = tenantRepository.save(tenant);

        authAuditLogger.logWithinTransaction(
                saved.getTenantId(),
                admin.getUserId(),
                null,
                "TENANT_APPROVE",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("status", saved.getStatus().name())
        );
        return toTenantView(saved);
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public TenantSummaryView lockTenant(String rawAccessToken, UUID tenantId) {
        Instant now = Instant.now();
        UserEntity admin = requireSystemPermission(rawAccessToken, "tenant.manage", "TENANT_LOCK", now);
        TenantEntity tenant = findTenant(tenantId);

        tenant.setStatus(TenantStatus.LOCKED);
        tenant.setAuthVersion(tenant.getAuthVersion() + 1);
        TenantEntity saved = tenantRepository.save(tenant);
        authSessionRepository.revokeAllActiveByTenantId(saved.getTenantId(), now, "TENANT_LOCKED");

        authAuditLogger.logWithinTransaction(
                saved.getTenantId(),
                admin.getUserId(),
                null,
                "TENANT_LOCK",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("authVersion", saved.getAuthVersion())
        );
        return toTenantView(saved);
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public TenantSummaryView unlockTenant(String rawAccessToken, UUID tenantId, Instant serviceExpiresAt) {
        Instant now = Instant.now();
        UserEntity admin = requireSystemPermission(rawAccessToken, "tenant.manage", "TENANT_UNLOCK", now);
        TenantEntity tenant = findTenant(tenantId);

        if (tenant.getStatus() == TenantStatus.PENDING) {
            throw AuthException.conflict("INVALID_TENANT_STATE", "Hộ kinh doanh đang chờ duyệt, vui lòng dùng thao tác phê duyệt.");
        }
        assertHasActiveOwner(tenant.getTenantId());

        if (serviceExpiresAt != null) {
            if (!serviceExpiresAt.isAfter(now)) {
                throw AuthException.badRequest("VALIDATION_ERROR", "Ngày hết hạn dịch vụ mới phải ở tương lai.");
            }
            tenant.setServiceExpiresAt(serviceExpiresAt);
        } else if (tenant.getServiceExpiresAt() != null && !tenant.getServiceExpiresAt().isAfter(now)) {
            throw AuthException.conflict(
                    "TENANT_EXPIRED",
                    "Gói dịch vụ đã hết hạn. Vui lòng gia hạn serviceExpiresAt trước khi mở khóa."
            );
        }

        tenant.setStatus(TenantStatus.ACTIVE);
        TenantEntity saved = tenantRepository.save(tenant);

        authAuditLogger.logWithinTransaction(
                saved.getTenantId(),
                admin.getUserId(),
                null,
                "TENANT_UNLOCK",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("status", saved.getStatus().name())
        );
        return toTenantView(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public SecurityPoliciesView getSecurityPolicies(String rawAccessToken) {
        requireSystemPermission(rawAccessToken, "policy.manage", "SECURITY_POLICY_VIEW", Instant.now());
        return buildPoliciesView();
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public SecurityPoliciesView updateSecurityPolicies(String rawAccessToken, Map<String, Object> updates) {
        Instant now = Instant.now();
        UserEntity admin = requireSystemPermission(rawAccessToken, "policy.manage", "SECURITY_POLICY_UPDATE", now);
        if (updates == null || updates.isEmpty()) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Vui lòng cung cấp ít nhất một chính sách cần cập nhật.");
        }

        Map<String, Object> validated = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : updates.entrySet()) {
            validated.put(entry.getKey(), SecurityPolicyValidator.validateAndNormalize(entry.getKey(), entry.getValue()));
        }

        for (Map.Entry<String, Object> entry : validated.entrySet()) {
            SecurityPolicyEntity entity = securityPolicyRepository.findById(entry.getKey())
                    .orElseGet(SecurityPolicyEntity::new);
            entity.setPolicyKey(entry.getKey());
            entity.setPolicyValue(Map.of("value", entry.getValue()));
            entity.setModifiedBy(admin.getUserId());
            securityPolicyRepository.save(entity);
        }
        securityPolicyRepository.flush();

        authAuditLogger.logWithinTransaction(
                null,
                admin.getUserId(),
                null,
                "SECURITY_POLICY_UPDATE",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("updatedKeys", List.copyOf(validated.keySet()))
        );

        return buildPoliciesView();
    }

    @Override
    @Transactional(readOnly = true)
    public AuditLogPageView queryAuditLogs(AuditLogQuery query) {
        requireSystemPermission(query.rawAccessToken(), "audit.view.system", "AUDIT_LOG_QUERY", Instant.now());
        int safePage = Math.max(0, query.page());
        int safeSize = Math.min(Math.max(1, query.size()), 100);

        Specification<AuthAuditLogEntity> spec = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (query.tenantId() != null) {
                predicates.add(cb.equal(root.get("tenantId"), query.tenantId()));
            }
            if (query.actorUserId() != null) {
                predicates.add(cb.equal(root.get("actorUserId"), query.actorUserId()));
            }
            if (query.action() != null && !query.action().isBlank()) {
                predicates.add(cb.equal(root.get("action"), query.action().trim()));
            }
            if (query.result() != null) {
                predicates.add(cb.equal(root.get("result"), query.result()));
            }
            if (query.from() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), query.from()));
            }
            if (query.to() != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("occurredAt"), query.to()));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };

        Page<AuthAuditLogEntity> pageResult = authAuditLogRepository.findAll(
                spec,
                PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "occurredAt"))
        );

        List<AuditLogEntryView> items = pageResult.getContent().stream()
                .map(entity -> new AuditLogEntryView(
                        entity.getAuditId(),
                        entity.getTenantId(),
                        entity.getActorUserId(),
                        entity.getTargetUserId(),
                        entity.getAction(),
                        entity.getSourceService(),
                        entity.getResult(),
                        entity.getDetails(),
                        entity.getOccurredAt()
                ))
                .toList();

        return new AuditLogPageView(
                items,
                pageResult.getNumber(),
                pageResult.getSize(),
                pageResult.getTotalElements(),
                pageResult.getTotalPages()
        );
    }

    private UserEntity requireSystemPermission(
            String rawAccessToken,
            String requiredPermission,
            String auditAction,
            Instant now
    ) {
        ActiveSessionContext caller = sessionSupport.requireCompletedOnboardingSession(rawAccessToken, now);
        UserEntity user = caller.user();
        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                user.getTenantId(),
                user.getUserId(),
                user.getRoleCode()
        );
        if (user.getRoleCode() != RoleCode.SYSTEM_ADMIN || !permissions.contains(requiredPermission)) {
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    null,
                    auditAction,
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "MISSING_SYSTEM_PERMISSION", "requiredPermission", requiredPermission)
            );
            throw AuthException.forbidden("FORBIDDEN", "Chỉ quản trị hệ thống mới có quyền thực hiện thao tác này.");
        }
        return user;
    }

    private TenantEntity findTenant(UUID tenantId) {
        return tenantRepository.findById(tenantId)
                .orElseThrow(() -> AuthException.notFound("TENANT_NOT_FOUND", "Không tìm thấy hộ kinh doanh."));
    }

    private void assertHasActiveOwner(UUID tenantId) {
        if (!userRepository.existsByTenantIdAndRoleCodeAndStatus(tenantId, RoleCode.OWNER, UserStatus.ACTIVE)) {
            throw AuthException.conflict(
                    "ACTIVE_OWNER_REQUIRED",
                    "Hộ kinh doanh phải có ít nhất một tài khoản Chủ hộ đang hoạt động trước khi kích hoạt."
            );
        }
    }

    private SecurityPoliciesView buildPoliciesView() {
        SecurityPolicySet effective = securityPolicyProvider.loadPolicies();
        Map<String, SecurityPolicyEntity> persisted = securityPolicyRepository.findAll().stream()
                .collect(Collectors.toMap(SecurityPolicyEntity::getPolicyKey, e -> e));

        List<SecurityPolicyEntryView> entries = SecurityPolicyDefaults.allDefaults().entrySet().stream()
                .map(defaultEntry -> {
                    SecurityPolicyEntity entity = persisted.get(defaultEntry.getKey());
                    if (entity == null) {
                        return new SecurityPolicyEntryView(defaultEntry.getKey(), defaultEntry.getValue(), null, null);
                    }
                    Object val = entity.getPolicyValue() == null ? defaultEntry.getValue() : entity.getPolicyValue().get("value");
                    return new SecurityPolicyEntryView(
                            entity.getPolicyKey(),
                            val == null ? defaultEntry.getValue() : val,
                            entity.getModifiedBy(),
                            entity.getUpdatedAt()
                    );
                })
                .toList();
        return new SecurityPoliciesView(effective, entries);
    }

    private static boolean matchesTenantSearch(TenantEntity tenant, String query) {
        if (query.isEmpty()) {
            return true;
        }
        return (tenant.getBusinessName() != null && tenant.getBusinessName().toLowerCase(Locale.ROOT).contains(query))
                || (tenant.getTaxCode() != null && tenant.getTaxCode().toLowerCase(Locale.ROOT).contains(query))
                || (tenant.getPhone() != null && tenant.getPhone().toLowerCase(Locale.ROOT).contains(query));
    }

    private static TenantSummaryView toTenantView(TenantEntity tenant) {
        return new TenantSummaryView(
                tenant.getTenantId(),
                tenant.getBusinessName(),
                tenant.getTaxCode(),
                tenant.getPhone(),
                tenant.getAddress(),
                tenant.getStatus(),
                tenant.getTimeZone(),
                tenant.getCurrency(),
                tenant.getServiceExpiresAt(),
                tenant.getAuthVersion(),
                tenant.getCreatedAt(),
                tenant.getUpdatedAt()
        );
    }
}
