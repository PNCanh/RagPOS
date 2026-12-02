package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Resolves the calling SYSTEM_ADMIN for platform administration use cases and checks one required permission.
 */
@Component
class SystemAdminAccessSupport {

    private static final String SOURCE_SERVICE = "authentication-service";

    private final AuthSessionSupport sessionSupport;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final AuthAuditLogger authAuditLogger;

    SystemAdminAccessSupport(
            AuthSessionSupport sessionSupport,
            EffectivePermissionResolver effectivePermissionResolver,
            AuthAuditLogger authAuditLogger
    ) {
        this.sessionSupport = sessionSupport;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.authAuditLogger = authAuditLogger;
    }

    UserEntity requireSystemAdmin(String rawAccessToken, String requiredPermission, String auditAction) {
        ActiveSessionContext context = sessionSupport.requireActiveSession(rawAccessToken, Instant.now());
        UserEntity caller = context.user();
        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                caller.getTenantId(), caller.getUserId(), caller.getRoleCode());
        if (!caller.getRoleCode().isSystemScoped() || !permissions.contains(requiredPermission)) {
            authAuditLogger.log(
                    caller.getTenantId(),
                    caller.getUserId(),
                    null,
                    auditAction,
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "MISSING_PERMISSION", "requiredPermission", requiredPermission)
            );
            throw AuthException.forbidden("FORBIDDEN", "Chức năng này chỉ dành cho quản trị hệ thống.");
        }
        return caller;
    }
}
