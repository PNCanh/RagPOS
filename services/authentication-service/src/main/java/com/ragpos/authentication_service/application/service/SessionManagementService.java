package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthSessionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.AuthenticatedSessionResult;
import com.ragpos.authentication_service.application.port.in.AuthenticatedUserView;
import com.ragpos.authentication_service.application.port.in.SessionManagementUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider.AccessTokenClaims;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.application.port.out.TokenHasher;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Manages refresh token rotation, reuse detection, logout revocation, and active profile lookup.
 */
@Service
public class SessionManagementService implements SessionManagementUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";

    private final AuthSessionRepository authSessionRepository;
    private final UserRepository userRepository;
    private final TokenHasher tokenHasher;
    private final JwtTokenProvider jwtTokenProvider;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;

    public SessionManagementService(
            AuthSessionRepository authSessionRepository,
            UserRepository userRepository,
            TokenHasher tokenHasher,
            JwtTokenProvider jwtTokenProvider,
            SecurityPolicyProvider securityPolicyProvider,
            EffectivePermissionResolver effectivePermissionResolver,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport
    ) {
        this.authSessionRepository = authSessionRepository;
        this.userRepository = userRepository;
        this.tokenHasher = tokenHasher;
        this.jwtTokenProvider = jwtTokenProvider;
        this.securityPolicyProvider = securityPolicyProvider;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.authAuditLogger = authAuditLogger;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public AuthenticatedSessionResult refreshSession(String rawRefreshToken) {
        Instant now = Instant.now();
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw AuthException.unauthorized("MISSING_REFRESH_TOKEN", "Không tìm thấy phiên đăng nhập. Vui lòng đăng nhập lại.");
        }

        String refreshHash = tokenHasher.hash(rawRefreshToken);
        AuthSessionEntity session = authSessionRepository.findByRefreshTokenHash(refreshHash)
                .orElseThrow(() -> AuthException.unauthorized("INVALID_REFRESH_TOKEN", "Phiên đăng nhập không hợp lệ hoặc đã hết hạn."));

        if (session.getRevokedAt() != null) {
            handleRevokedSessionAccess(session, now);
        }

        if (!session.getExpiresAt().isAfter(now)) {
            throw AuthException.unauthorized("REFRESH_TOKEN_EXPIRED", "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.");
        }

        PrincipalBundle principal = validateActivePrincipal(session, now);

        int updated = authSessionRepository.revokeIfActive(session.getSessionId(), now, "ROTATED");
        if (updated == 0) {
            AuthSessionEntity latest = authSessionRepository.findById(session.getSessionId()).orElse(session);
            handleRevokedSessionAccess(latest, now);
        }

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        AuthenticatedSessionResult rotated = sessionSupport.issueSession(principal.user(), principal.tenant(), policy, now);

        authAuditLogger.log(
                principal.user().getTenantId(),
                principal.user().getUserId(),
                principal.user().getUserId(),
                "TOKEN_REFRESH",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("previousSessionId", session.getSessionId().toString())
        );
        return rotated;
    }

    private void handleRevokedSessionAccess(AuthSessionEntity session, Instant now) {
        if ("ROTATED".equals(session.getRevokeReason())) {
            authSessionRepository.revokeAllActiveByUserId(session.getUserId(), now, "REFRESH_TOKEN_REUSE");
            authAuditLogger.log(
                    session.getTenantId(),
                    session.getUserId(),
                    session.getUserId(),
                    "REFRESH_TOKEN_REUSE",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("sessionId", session.getSessionId().toString())
            );
        }
        throw AuthException.unauthorized("SESSION_REVOKED", "Phiên đăng nhập đã bị thu hồi. Vui lòng đăng nhập lại.");
    }

    @Override
    @Transactional
    public void logout(String rawRefreshToken, String rawAccessToken) {
        Instant now = Instant.now();
        AuthSessionEntity targetSession = null;

        if (rawRefreshToken != null && !rawRefreshToken.isBlank()) {
            targetSession = authSessionRepository.findByRefreshTokenHash(tokenHasher.hash(rawRefreshToken)).orElse(null);
        }
        if (targetSession == null && rawAccessToken != null && !rawAccessToken.isBlank()) {
            try {
                AccessTokenClaims claims = jwtTokenProvider.parseAndValidate(rawAccessToken);
                targetSession = authSessionRepository.findById(claims.sessionId()).orElse(null);
            } catch (AuthException ignored) {
                // Best-effort revocation on logout; cookies are cleared regardless.
            }
        }

        if (targetSession != null && targetSession.getRevokedAt() == null) {
            targetSession.setRevokedAt(now);
            targetSession.setRevokeReason("LOGOUT");
            authSessionRepository.save(targetSession);
            authAuditLogger.log(
                    targetSession.getTenantId(),
                    targetSession.getUserId(),
                    targetSession.getUserId(),
                    "LOGOUT",
                    SOURCE_SERVICE,
                    AuditResult.SUCCEEDED,
                    Map.of("sessionId", targetSession.getSessionId().toString())
            );
        }
    }

    @Override
    @Transactional(readOnly = true)
    public AuthenticatedUserView getCurrentUser(String rawAccessToken) {
        Instant now = Instant.now();
        if (rawAccessToken == null || rawAccessToken.isBlank()) {
            throw AuthException.unauthorized("UNAUTHORIZED", "Vui lòng đăng nhập để tiếp tục.");
        }

        AccessTokenClaims claims = jwtTokenProvider.parseAndValidate(rawAccessToken);
        AuthSessionEntity session = authSessionRepository.findById(claims.sessionId())
                .orElseThrow(() -> AuthException.unauthorized("SESSION_NOT_FOUND", "Phiên đăng nhập không tồn tại."));

        if (session.getRevokedAt() != null || !session.getExpiresAt().isAfter(now)) {
            throw AuthException.unauthorized("SESSION_REVOKED", "Phiên đăng nhập đã hết hạn hoặc bị thu hồi.");
        }
        if (!claims.userId().equals(session.getUserId())
                || claims.userAuthVersion() != session.getUserAuthVersion()
                || !Objects.equals(claims.tenantAuthVersion(), session.getTenantAuthVersion())) {
            throw AuthException.unauthorized("SESSION_INVALIDATED", "Phiên đăng nhập không còn hợp lệ.");
        }

        PrincipalBundle principal = validateActivePrincipalReadOnly(session, now);
        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                principal.user().getTenantId(),
                principal.user().getUserId(),
                principal.user().getRoleCode()
        );
        return sessionSupport.toUserView(principal.user(), principal.tenant(), permissions);
    }

    private PrincipalBundle validateActivePrincipal(AuthSessionEntity session, Instant now) {
        try {
            return validateActivePrincipalReadOnly(session, now);
        } catch (AuthException ex) {
            if (session.getRevokedAt() == null) {
                session.setRevokedAt(now);
                session.setRevokeReason("PRINCIPAL_INVALIDATED");
                authSessionRepository.save(session);
            }
            throw ex;
        }
    }

    private PrincipalBundle validateActivePrincipalReadOnly(AuthSessionEntity session, Instant now) {
        UserEntity user = userRepository.findById(session.getUserId())
                .orElseThrow(() -> AuthException.unauthorized("USER_NOT_FOUND", "Tài khoản không tồn tại."));
        TenantEntity tenant = sessionSupport.resolveTenant(user.getTenantId());

        try {
            sessionSupport.assertUserActive(user, now);
            sessionSupport.assertTenantActive(tenant, now);
        } catch (AuthException ex) {
            throw new AuthException(ex.getErrorCode(), 401, ex.getMessage());
        }

        if (session.getUserAuthVersion() != user.getAuthVersion()
                || (tenant != null && !Objects.equals(session.getTenantAuthVersion(), tenant.getAuthVersion()))) {
            throw AuthException.unauthorized("SESSION_INVALIDATED", "Quyền hoặc trạng thái tài khoản đã thay đổi. Vui lòng đăng nhập lại.");
        }
        return new PrincipalBundle(user, tenant);
    }

    private record PrincipalBundle(UserEntity user, TenantEntity tenant) {
    }
}
