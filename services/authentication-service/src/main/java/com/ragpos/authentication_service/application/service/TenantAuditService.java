package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthAuditLogEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.AuditLogEntryView;
import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.AuditLogPageView;
import com.ragpos.authentication_service.application.port.in.TenantAuditUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tenant-scoped security audit log query enforced by the caller's session tenantId and audit.view.tenant permission.
 */
@Service
public class TenantAuditService implements TenantAuditUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";
    private static final String REQUIRED_PERMISSION = "audit.view.tenant";

    private final AuthAuditLogRepository authAuditLogRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;

    public TenantAuditService(
            AuthAuditLogRepository authAuditLogRepository,
            EffectivePermissionResolver effectivePermissionResolver,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport
    ) {
        this.authAuditLogRepository = authAuditLogRepository;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.authAuditLogger = authAuditLogger;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(readOnly = true)
    public AuditLogPageView queryTenantAuditLogs(TenantAuditLogQuery query) {
        ActiveSessionContext caller = sessionSupport.requireCompletedOnboardingSession(
                query.rawAccessToken(),
                Instant.now()
        );
        UUID tenantId = caller.user().getTenantId();
        if (caller.tenant() == null || tenantId == null) {
            throw AuthException.forbidden(
                    "TENANT_CONTEXT_REQUIRED",
                    "Tài khoản quản trị hệ thống không thuộc hộ kinh doanh POS."
            );
        }

        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                tenantId,
                caller.user().getUserId(),
                caller.user().getRoleCode()
        );
        if (!permissions.contains(REQUIRED_PERMISSION)) {
            authAuditLogger.log(
                    tenantId,
                    caller.user().getUserId(),
                    null,
                    "TENANT_AUDIT_LOG_QUERY",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "MISSING_PERMISSION", "requiredPermission", REQUIRED_PERMISSION)
            );
            throw AuthException.forbidden(
                    "FORBIDDEN",
                    "Bạn không có quyền xem nhật ký bảo mật của hộ kinh doanh."
            );
        }

        int safePage = Math.max(0, query.page());
        int safeSize = Math.min(Math.max(1, query.size()), 100);

        Specification<AuthAuditLogEntity> spec = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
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
}
