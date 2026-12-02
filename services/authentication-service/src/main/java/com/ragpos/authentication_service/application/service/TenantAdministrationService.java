package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.TenantAdministrationUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * SYSTEM_ADMIN management of tenants (FR01/UC02): approval, lock/unlock (revokes every tenant session) and service extension.
 */
@Service
public class TenantAdministrationService implements TenantAdministrationUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";
    private static final String REQUIRED_PERMISSION = "tenant.manage";

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final AuthSessionRepository authSessionRepository;
    private final AuthAuditLogger authAuditLogger;
    private final SystemAdminAccessSupport adminAccess;

    public TenantAdministrationService(
            TenantRepository tenantRepository,
            UserRepository userRepository,
            AuthSessionRepository authSessionRepository,
            AuthAuditLogger authAuditLogger,
            SystemAdminAccessSupport adminAccess
    ) {
        this.tenantRepository = tenantRepository;
        this.userRepository = userRepository;
        this.authSessionRepository = authSessionRepository;
        this.authAuditLogger = authAuditLogger;
        this.adminAccess = adminAccess;
    }

    @Override
    @Transactional(readOnly = true)
    public List<TenantAdminView> listTenants(String rawAccessToken, TenantStatus status) {
        adminAccess.requireSystemAdmin(rawAccessToken, REQUIRED_PERMISSION, "TENANT_LIST");
        List<TenantEntity> tenants = status == null
                ? tenantRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"))
                : tenantRepository.findByStatusOrderByCreatedAtDesc(status);
        if (tenants.isEmpty()) {
            return List.of();
        }
        Map<UUID, UserEntity> owners = userRepository
                .findByRoleCodeAndTenantIdIn(RoleCode.OWNER, tenants.stream().map(TenantEntity::getTenantId).toList())
                .stream()
                .collect(Collectors.toMap(UserEntity::getTenantId, Function.identity(), (a, b) -> a));
        return tenants.stream().map(t -> toView(t, owners.get(t.getTenantId()))).toList();
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public TenantAdminView approveTenant(String rawAccessToken, UUID tenantId) {
        UserEntity admin = adminAccess.requireSystemAdmin(rawAccessToken, REQUIRED_PERMISSION, "TENANT_APPROVE");
        TenantEntity tenant = requireTenant(tenantId);
        if (tenant.getStatus() != TenantStatus.PENDING) {
            throw AuthException.conflict("TENANT_NOT_PENDING", "Hộ kinh doanh không ở trạng thái chờ phê duyệt.");
        }
        tenant.setStatus(TenantStatus.ACTIVE);
        TenantEntity saved = tenantRepository.save(tenant);
        audit(admin, saved, "TENANT_APPROVE", Map.of("status", saved.getStatus().name()));
        return toView(saved, findOwner(saved.getTenantId()));
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public TenantAdminView lockTenant(String rawAccessToken, UUID tenantId) {
        UserEntity admin = adminAccess.requireSystemAdmin(rawAccessToken, REQUIRED_PERMISSION, "TENANT_LOCK");
        TenantEntity tenant = requireTenant(tenantId);
        if (tenant.getStatus() == TenantStatus.LOCKED) {
            throw AuthException.conflict("TENANT_ALREADY_LOCKED", "Hộ kinh doanh đã bị khóa.");
        }
        if (tenant.getStatus() == TenantStatus.PENDING) {
            throw AuthException.conflict("TENANT_NOT_ACTIVE", "Hộ kinh doanh chưa được phê duyệt nên không thể khóa.");
        }
        tenant.setStatus(TenantStatus.LOCKED);
        tenant.setAuthVersion(tenant.getAuthVersion() + 1);
        TenantEntity saved = tenantRepository.save(tenant);
        int revoked = authSessionRepository.revokeAllActiveByTenantId(saved.getTenantId(), Instant.now(), "TENANT_LOCKED");
        audit(admin, saved, "TENANT_LOCK", Map.of("authVersion", saved.getAuthVersion(), "revokedSessions", revoked));
        return toView(saved, findOwner(saved.getTenantId()));
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public TenantAdminView unlockTenant(String rawAccessToken, UUID tenantId) {
        UserEntity admin = adminAccess.requireSystemAdmin(rawAccessToken, REQUIRED_PERMISSION, "TENANT_UNLOCK");
        TenantEntity tenant = requireTenant(tenantId);
        if (tenant.getStatus() != TenantStatus.LOCKED) {
            throw AuthException.conflict("TENANT_NOT_LOCKED", "Hộ kinh doanh hiện không bị khóa.");
        }
        boolean expired = tenant.getServiceExpiresAt() != null && !tenant.getServiceExpiresAt().isAfter(Instant.now());
        tenant.setStatus(expired ? TenantStatus.EXPIRED : TenantStatus.ACTIVE);
        TenantEntity saved = tenantRepository.save(tenant);
        audit(admin, saved, "TENANT_UNLOCK", Map.of("status", saved.getStatus().name()));
        return toView(saved, findOwner(saved.getTenantId()));
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public TenantAdminView extendTenant(String rawAccessToken, UUID tenantId, int months) {
        UserEntity admin = adminAccess.requireSystemAdmin(rawAccessToken, REQUIRED_PERMISSION, "TENANT_EXTEND");
        if (months < 1 || months > 60) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Số tháng gia hạn phải từ 1 đến 60.",
                    Map.of("months", "Số tháng gia hạn phải từ 1 đến 60."));
        }
        TenantEntity tenant = requireTenant(tenantId);
        if (tenant.getStatus() == TenantStatus.PENDING) {
            throw AuthException.conflict("TENANT_NOT_ACTIVE", "Phê duyệt hộ kinh doanh trước khi gia hạn dịch vụ.");
        }
        Instant now = Instant.now();
        Instant base = tenant.getServiceExpiresAt() != null && tenant.getServiceExpiresAt().isAfter(now)
                ? tenant.getServiceExpiresAt()
                : now;
        Instant newExpiry = ZonedDateTime.ofInstant(base, ZoneOffset.UTC).plusMonths(months).toInstant();
        tenant.setServiceExpiresAt(newExpiry);
        if (tenant.getStatus() == TenantStatus.EXPIRED) {
            tenant.setStatus(TenantStatus.ACTIVE);
        }
        TenantEntity saved = tenantRepository.save(tenant);
        audit(admin, saved, "TENANT_EXTEND", Map.of(
                "months", months,
                "serviceExpiresAt", newExpiry.toString(),
                "status", saved.getStatus().name()));
        return toView(saved, findOwner(saved.getTenantId()));
    }

    private TenantEntity requireTenant(UUID tenantId) {
        return tenantRepository.findById(tenantId)
                .orElseThrow(() -> AuthException.notFound("TENANT_NOT_FOUND", "Không tìm thấy hộ kinh doanh."));
    }

    private UserEntity findOwner(UUID tenantId) {
        return userRepository.findByRoleCodeAndTenantIdIn(RoleCode.OWNER, List.of(tenantId)).stream()
                .findFirst()
                .orElse(null);
    }

    private void audit(UserEntity admin, TenantEntity tenant, String action, Map<String, Object> details) {
        authAuditLogger.log(tenant.getTenantId(), admin.getUserId(), null, action, SOURCE_SERVICE, AuditResult.SUCCEEDED, details);
    }

    private static TenantAdminView toView(TenantEntity tenant, UserEntity owner) {
        return new TenantAdminView(
                tenant.getTenantId(),
                tenant.getBusinessName(),
                tenant.getTaxCode(),
                tenant.getPhone(),
                tenant.getAddress(),
                tenant.getStatus(),
                tenant.getServiceExpiresAt(),
                tenant.getCreatedAt(),
                owner == null ? null : owner.getFullName(),
                owner == null ? null : owner.getEmailNormalized(),
                owner == null ? null : owner.getPhoneNormalized()
        );
    }
}
