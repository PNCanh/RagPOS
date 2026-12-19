package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthSessionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.AuthenticatedSessionResult;
import com.ragpos.authentication_service.application.port.in.AuthenticatedUserView;
import com.ragpos.authentication_service.application.port.out.EffectivePermissionResolver;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider.AccessTokenClaims;
import com.ragpos.authentication_service.application.port.out.JwtTokenProvider.IssuedAccessToken;
import com.ragpos.authentication_service.application.port.out.RefreshTokenGenerator;
import com.ragpos.authentication_service.application.port.out.TokenHasher;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import com.ragpos.authentication_service.domain.model.UserStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Shared principal checks, session issuance, and user view projection for auth use cases.
 */
@Component
public class AuthSessionSupport {

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final AuthSessionRepository authSessionRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final RefreshTokenGenerator refreshTokenGenerator;
    private final TokenHasher tokenHasher;
    private final JwtTokenProvider jwtTokenProvider;

    public AuthSessionSupport(
            TenantRepository tenantRepository,
            UserRepository userRepository,
            AuthSessionRepository authSessionRepository,
            EffectivePermissionResolver effectivePermissionResolver,
            RefreshTokenGenerator refreshTokenGenerator,
            TokenHasher tokenHasher,
            JwtTokenProvider jwtTokenProvider
    ) {
        this.tenantRepository = tenantRepository;
        this.userRepository = userRepository;
        this.authSessionRepository = authSessionRepository;
        this.effectivePermissionResolver = effectivePermissionResolver;
        this.refreshTokenGenerator = refreshTokenGenerator;
        this.tokenHasher = tokenHasher;
        this.jwtTokenProvider = jwtTokenProvider;
    }

    public TenantEntity resolveTenant(UUID tenantId) {
        if (tenantId == null) {
            return null;
        }
        return tenantRepository.findById(tenantId)
                .orElseThrow(() -> AuthException.unauthorized("TENANT_NOT_FOUND", "Không tìm thấy hộ kinh doanh liên kết."));
    }

    public void assertUserActive(UserEntity user, Instant now) {
        if (user.getStatus() == UserStatus.LOCKED
                || (user.getLockedUntil() != null && user.getLockedUntil().isAfter(now))) {
            throw AuthException.forbidden(
                    "ACCOUNT_LOCKED",
                    "Tài khoản đã bị khóa do nhập sai quá số lần quy định hoặc bởi quản trị viên. Vui lòng liên hệ Quản lý/Chủ hộ."
            );
        }
        if (user.getStatus() == UserStatus.DISABLED) {
            throw AuthException.forbidden("ACCOUNT_DISABLED", "Tài khoản đã ngừng hoạt động.");
        }
    }

    public void assertTenantActive(TenantEntity tenant, Instant now) {
        if (tenant == null) {
            return;
        }
        if (tenant.getStatus() == TenantStatus.PENDING) {
            throw AuthException.forbidden("TENANT_PENDING", "Hộ kinh doanh đang chờ Admin hệ thống phê duyệt.");
        }
        if (tenant.getStatus() == TenantStatus.LOCKED) {
            throw AuthException.forbidden("TENANT_LOCKED", "Hộ kinh doanh hiện đang bị khóa. Vui lòng liên hệ quản trị hệ thống.");
        }
        if (tenant.getStatus() == TenantStatus.EXPIRED
                || (tenant.getServiceExpiresAt() != null && !tenant.getServiceExpiresAt().isAfter(now))) {
            throw AuthException.forbidden("TENANT_EXPIRED", "Gói dịch vụ của hộ kinh doanh đã hết hạn. Vui lòng liên hệ quản trị hệ thống.");
        }
    }

    public AuthenticatedSessionResult issueSession(
            UserEntity user,
            TenantEntity tenant,
            SecurityPolicySet policy,
            Instant now
    ) {
        List<String> permissions = effectivePermissionResolver.resolvePermissions(
                user.getTenantId(),
                user.getUserId(),
                user.getRoleCode()
        );

        String rawRefreshToken = refreshTokenGenerator.generateToken();
        String refreshTokenHash = tokenHasher.hash(rawRefreshToken);
        Instant refreshExpiresAt = now.plus(policy.refreshTokenTtlDays(), ChronoUnit.DAYS);

        AuthSessionEntity session = new AuthSessionEntity();
        session.setTenantId(user.getTenantId());
        session.setUserId(user.getUserId());
        session.setRefreshTokenHash(refreshTokenHash);
        session.setUserAuthVersion(user.getAuthVersion());
        session.setTenantAuthVersion(tenant == null ? null : tenant.getAuthVersion());
        session.setExpiresAt(refreshExpiresAt);
        session.setLastUsedAt(now);
        AuthSessionEntity savedSession = authSessionRepository.save(session);

        Instant accessExpiresAt = now.plus(policy.accessTokenTtlMinutes(), ChronoUnit.MINUTES);
        IssuedAccessToken issuedAccess = jwtTokenProvider.issueAccessToken(
                new AccessTokenClaims(
                        user.getUserId(),
                        user.getTenantId(),
                        user.getRoleCode(),
                        permissions,
                        savedSession.getSessionId(),
                        user.getAuthVersion(),
                        tenant == null ? null : tenant.getAuthVersion()
                ),
                now,
                accessExpiresAt
        );

        long accessMaxAgeSeconds = Math.max(1L, Duration.ofMinutes(policy.accessTokenTtlMinutes()).getSeconds());
        long refreshMaxAgeSeconds = Math.max(1L, Duration.ofDays(policy.refreshTokenTtlDays()).getSeconds());

        return new AuthenticatedSessionResult(
                toUserView(user, tenant, permissions),
                issuedAccess.token(),
                issuedAccess.expiresAt(),
                rawRefreshToken,
                refreshExpiresAt,
                accessMaxAgeSeconds,
                refreshMaxAgeSeconds
        );
    }

    public AuthenticatedUserView toUserView(UserEntity user, TenantEntity tenant, List<String> permissions) {
        return new AuthenticatedUserView(
                user.getUserId(),
                user.getTenantId(),
                tenant == null ? null : tenant.getBusinessName(),
                user.getFullName(),
                user.getEmailNormalized(),
                user.getPhoneNormalized(),
                user.getRoleCode(),
                permissions,
                user.isMustChangePassword(),
                user.isMustSetupPin()
        );
    }

    /**
     * Validates an access token against both JWT signature/claims and persistent session/version state.
     */
    public ActiveSessionContext requireActiveSession(String rawAccessToken, Instant now) {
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
        return new ActiveSessionContext(session, principal.user(), principal.tenant());
    }

    public ActiveSessionContext requireCompletedOnboardingSession(String rawAccessToken, Instant now) {
        ActiveSessionContext context = requireActiveSession(rawAccessToken, now);
        if (context.user().isMustChangePassword()) {
            throw AuthException.forbidden(
                    "PASSWORD_CHANGE_REQUIRED",
                    "Tài khoản cần đổi mật khẩu trước khi tiếp tục."
            );
        }
        if (context.user().isMustSetupPin()) {
            throw AuthException.forbidden(
                    "PIN_SETUP_REQUIRED",
                    "Tài khoản cần thiết lập mã PIN trước khi tiếp tục."
            );
        }
        return context;
    }

    /**
     * Verifies that a persisted session's user and tenant are active and their auth versions still match.
     */
    public PrincipalBundle validateActivePrincipalReadOnly(AuthSessionEntity session, Instant now) {
        UserEntity user = userRepository.findById(session.getUserId())
                .orElseThrow(() -> AuthException.unauthorized("USER_NOT_FOUND", "Tài khoản không tồn tại."));
        TenantEntity tenant = resolveTenant(user.getTenantId());

        try {
            assertUserActive(user, now);
            assertTenantActive(tenant, now);
        } catch (AuthException ex) {
            throw new AuthException(ex.getErrorCode(), 401, ex.getMessage());
        }

        if (session.getUserAuthVersion() != user.getAuthVersion()
                || (tenant != null && !Objects.equals(session.getTenantAuthVersion(), tenant.getAuthVersion()))) {
            throw AuthException.unauthorized("SESSION_INVALIDATED", "Quyền hoặc trạng thái tài khoản đã thay đổi. Vui lòng đăng nhập lại.");
        }
        return new PrincipalBundle(user, tenant);
    }

    public record PrincipalBundle(UserEntity user, TenantEntity tenant) {
    }

    public record ActiveSessionContext(AuthSessionEntity session, UserEntity user, TenantEntity tenant) {
    }
}
