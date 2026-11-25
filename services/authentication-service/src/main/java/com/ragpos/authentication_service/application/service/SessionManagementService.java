package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthSessionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.application.port.in.AuthenticatedSessionResult;
import com.ragpos.authentication_service.application.port.in.AuthenticatedUserView;
import com.ragpos.authentication_service.application.port.in.SessionManagementUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider.AccessTokenClaims;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.application.port.out.TokenHasher;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.PrincipalBundle;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Manages refresh token rotation, reuse detection, logout revocation, and active profile lookup.
 */
@Service
public class SessionManagementService implements SessionManagementUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";

    private final AuthSessionRepository authSessionRepository;
    private final TokenHasher tokenHasher;
    private final JwtTokenProvider jwtTokenProvider;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;

    public SessionManagementService(
            AuthSessionRepository authSessionRepository,
            TokenHasher tokenHasher,
            JwtTokenProvider jwtTokenProvider,
            SecurityPolicyProvider securityPolicyProvider,
            EffectivePermissionResolver effectivePermissionResolver,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport
    ) {
        this.authSessionRepository = authSessionRepository;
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
        ActiveSessionContext active = sessionSupport.requireActiveSession(rawAccessToken, Instant.now());
        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                active.user().getTenantId(),
                active.user().getUserId(),
                active.user().getRoleCode()
        );
        return sessionSupport.toUserView(active.user(), active.tenant(), permissions);
    }

    private PrincipalBundle validateActivePrincipal(AuthSessionEntity session, Instant now) {
        try {
            return sessionSupport.validateActivePrincipalReadOnly(session, now);
        } catch (AuthException ex) {
            if (session.getRevokedAt() == null) {
                session.setRevokedAt(now);
                session.setRevokeReason("PRINCIPAL_INVALIDATED");
                authSessionRepository.save(session);
            }
            throw ex;
        }
    }
}
