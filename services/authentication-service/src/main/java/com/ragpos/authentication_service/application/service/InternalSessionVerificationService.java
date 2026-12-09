package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthSessionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.VerifyInternalSessionUseCase;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.domain.model.AuthException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Verifies session liveness, auth versions, user/tenant status, and resolves live effective permissions.
 */
@Service
public class InternalSessionVerificationService implements VerifyInternalSessionUseCase {

    private final AuthSessionRepository authSessionRepository;
    private final UserRepository userRepository;
    private final TenantRepository tenantRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final AuthSessionSupport sessionSupport;

    public InternalSessionVerificationService(
            AuthSessionRepository authSessionRepository,
            UserRepository userRepository,
            TenantRepository tenantRepository,
            EffectivePermissionResolver effectivePermissionResolver,
            AuthSessionSupport sessionSupport
    ) {
        this.authSessionRepository = authSessionRepository;
        this.userRepository = userRepository;
        this.tenantRepository = tenantRepository;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(readOnly = true)
    public VerifySessionResult verifySession(VerifySessionCommand command) {
        Instant now = Instant.now();
        AuthSessionEntity session = authSessionRepository.findById(command.sessionId()).orElse(null);
        if (session == null) {
            return VerifySessionResult.invalid("SESSION_NOT_FOUND");
        }
        if (session.getRevokedAt() != null) {
            return VerifySessionResult.invalid("SESSION_REVOKED");
        }
        if (!session.getExpiresAt().isAfter(now)) {
            return VerifySessionResult.invalid("SESSION_EXPIRED");
        }
        if (!Objects.equals(session.getUserId(), command.userId())
                || !Objects.equals(session.getTenantId(), command.tenantId())
                || session.getUserAuthVersion() != command.userAuthVersion()
                || !Objects.equals(session.getTenantAuthVersion(), command.tenantAuthVersion())) {
            return VerifySessionResult.invalid("SESSION_INVALIDATED");
        }

        UserEntity user = userRepository.findById(session.getUserId()).orElse(null);
        if (user == null) {
            return VerifySessionResult.invalid("USER_NOT_FOUND");
        }
        if (!Objects.equals(user.getTenantId(), command.tenantId())
                || user.getAuthVersion() != command.userAuthVersion()) {
            return VerifySessionResult.invalid("USER_VERSION_MISMATCH");
        }

        TenantEntity tenant = null;
        if (user.getTenantId() != null) {
            tenant = tenantRepository.findById(user.getTenantId()).orElse(null);
            if (tenant == null) {
                return VerifySessionResult.invalid("TENANT_NOT_FOUND");
            }
            if (!Objects.equals(tenant.getAuthVersion(), command.tenantAuthVersion())) {
                return VerifySessionResult.invalid("TENANT_VERSION_MISMATCH");
            }
        }

        try {
            sessionSupport.assertUserActive(user, now);
            sessionSupport.assertTenantActive(tenant, now);
        } catch (AuthException ex) {
            return VerifySessionResult.invalid(ex.getErrorCode());
        }

        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                user.getTenantId(),
                user.getUserId(),
                user.getRoleCode()
        );

        return new VerifySessionResult(
                true,
                null,
                session.getSessionId(),
                user.getUserId(),
                user.getTenantId(),
                user.getRoleCode(),
                permissions,
                user.isMustChangePassword(),
                user.isMustSetupPin()
        );
    }
}
