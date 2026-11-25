package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthSessionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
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
import java.util.UUID;

/**
 * Shared principal checks, session issuance, and user view projection for auth use cases.
 */
@Component
public class AuthSessionSupport {

    private final TenantRepository tenantRepository;
    private final AuthSessionRepository authSessionRepository;
    private final EffectivePermissionResolver effectivePermissionResolver;
    private final RefreshTokenGenerator refreshTokenGenerator;
    private final TokenHasher tokenHasher;
    private final JwtTokenProvider jwtTokenProvider;

    public AuthSessionSupport(
            TenantRepository tenantRepository,
            AuthSessionRepository authSessionRepository,
            EffectivePermissionResolver effectivePermissionResolver,
            RefreshTokenGenerator refreshTokenGenerator,
            TokenHasher tokenHasher,
            JwtTokenProvider jwtTokenProvider
    ) {
        this.tenantRepository = tenantRepository;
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
}
