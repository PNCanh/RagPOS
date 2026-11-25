package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.AuthenticatePasswordUseCase;
import com.ragpos.authentication_service.application.port.in.AuthenticatedSessionResult;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.model.UserStatus;
import com.ragpos.authentication_service.domain.service.IdentifierNormalizer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Handles FR01 / UC01 standard login with Email/Phone and password across all roles.
 */
@Service
public class PasswordAuthenticationService implements AuthenticatePasswordUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";
    private static final String INVALID_CREDENTIALS_MESSAGE = "Email/Số điện thoại hoặc mật khẩu không chính xác.";

    private final UserRepository userRepository;
    private final AuthSessionRepository authSessionRepository;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final SecretHasher secretHasher;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;

    public PasswordAuthenticationService(
            UserRepository userRepository,
            AuthSessionRepository authSessionRepository,
            SecurityPolicyProvider securityPolicyProvider,
            SecretHasher secretHasher,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport
    ) {
        this.userRepository = userRepository;
        this.authSessionRepository = authSessionRepository;
        this.securityPolicyProvider = securityPolicyProvider;
        this.secretHasher = secretHasher;
        this.authAuditLogger = authAuditLogger;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public AuthenticatedSessionResult loginWithPassword(LoginPasswordCommand command) {
        Instant now = Instant.now();
        String rawIdentifier = command.identifier() == null ? "" : command.identifier().trim();
        if (rawIdentifier.isEmpty() || command.password() == null || command.password().isEmpty()) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Vui lòng nhập đầy đủ thông tin đăng nhập và mật khẩu.");
        }

        UserEntity user = findUserByIdentifier(rawIdentifier).orElse(null);
        if (user == null) {
            authAuditLogger.log(
                    null,
                    null,
                    null,
                    "LOGIN_PASSWORD",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "USER_NOT_FOUND")
            );
            throw AuthException.unauthorized("INVALID_CREDENTIALS", INVALID_CREDENTIALS_MESSAGE);
        }

        TenantEntity tenant = sessionSupport.resolveTenant(user.getTenantId());
        if (!matchesOptionalTenantCode(command.tenantCode(), tenant)) {
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    user.getUserId(),
                    "LOGIN_PASSWORD",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "TENANT_CODE_MISMATCH")
            );
            throw AuthException.unauthorized("INVALID_CREDENTIALS", INVALID_CREDENTIALS_MESSAGE);
        }

        try {
            sessionSupport.assertUserActive(user, now);
        } catch (AuthException ex) {
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    user.getUserId(),
                    "LOGIN_PASSWORD",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", ex.getErrorCode())
            );
            throw ex;
        }

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        if (!secretHasher.matches(command.password(), user.getPasswordHash())) {
            handleWrongPassword(user, policy, now);
        }

        try {
            sessionSupport.assertTenantActive(tenant, now);
        } catch (AuthException ex) {
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    user.getUserId(),
                    "LOGIN_PASSWORD",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", ex.getErrorCode())
            );
            throw ex;
        }

        user.setPasswordFailCount(0);
        user.setLastLoginAt(now);
        UserEntity savedUser = userRepository.save(user);

        AuthenticatedSessionResult result = sessionSupport.issueSession(savedUser, tenant, policy, now);

        authAuditLogger.log(
                savedUser.getTenantId(),
                savedUser.getUserId(),
                savedUser.getUserId(),
                "LOGIN_PASSWORD",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("role", savedUser.getRoleCode().name())
        );
        return result;
    }

    private Optional<UserEntity> findUserByIdentifier(String rawIdentifier) {
        if (IdentifierNormalizer.looksLikeEmail(rawIdentifier)) {
            String normalizedEmail = IdentifierNormalizer.normalizeEmail(rawIdentifier);
            return normalizedEmail == null ? Optional.empty() : userRepository.findByEmailNormalized(normalizedEmail);
        }
        String normalizedPhone = IdentifierNormalizer.normalizePhone(rawIdentifier);
        return normalizedPhone == null ? Optional.empty() : userRepository.findByPhoneNormalized(normalizedPhone);
    }

    private boolean matchesOptionalTenantCode(String rawTenantCode, TenantEntity tenant) {
        if (rawTenantCode == null || rawTenantCode.trim().isEmpty()) {
            return true;
        }
        if (tenant == null) {
            return false;
        }
        String trimmed = rawTenantCode.trim();
        try {
            if (UUID.fromString(trimmed).equals(tenant.getTenantId())) {
                return true;
            }
        } catch (IllegalArgumentException ignored) {
            // Fall through to tax code matching.
        }
        String normalizedTaxCode = IdentifierNormalizer.normalizeTaxCode(trimmed);
        return normalizedTaxCode != null && normalizedTaxCode.equals(tenant.getTaxCode());
    }

    private void handleWrongPassword(UserEntity user, SecurityPolicySet policy, Instant now) {
        int nextFailCount = user.getPasswordFailCount() + 1;
        user.setPasswordFailCount(nextFailCount);

        if (nextFailCount >= policy.maxFailedAttempts()) {
            user.setStatus(UserStatus.LOCKED);
            user.setAuthVersion(user.getAuthVersion() + 1);
            userRepository.save(user);
            authSessionRepository.revokeAllActiveByUserId(user.getUserId(), now, "PASSWORD_MAX_ATTEMPTS");
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    user.getUserId(),
                    "LOGIN_PASSWORD",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "MAX_FAILED_ATTEMPTS", "failCount", nextFailCount)
            );
            throw AuthException.forbidden(
                    "ACCOUNT_LOCKED",
                    "Bạn đã nhập sai mật khẩu quá " + policy.maxFailedAttempts()
                            + " lần. Tài khoản đã bị khóa, vui lòng liên hệ Quản lý/Chủ hộ để mở khóa."
            );
        }

        userRepository.save(user);
        authAuditLogger.log(
                user.getTenantId(),
                user.getUserId(),
                user.getUserId(),
                "LOGIN_PASSWORD",
                SOURCE_SERVICE,
                AuditResult.FAILED,
                Map.of("reason", "INVALID_PASSWORD", "failCount", nextFailCount)
        );
        throw AuthException.unauthorized("INVALID_CREDENTIALS", INVALID_CREDENTIALS_MESSAGE);
    }
}
