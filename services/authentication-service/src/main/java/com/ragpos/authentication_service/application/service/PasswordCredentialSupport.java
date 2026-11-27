package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import com.ragpos.authentication_service.domain.model.UserStatus;
import com.ragpos.authentication_service.domain.service.IdentifierNormalizer;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Shared credential lookup, password reuse validation, and atomic password-rotation helpers.
 */
@Component
class PasswordCredentialSupport {

    private static final String SOURCE_SERVICE = "authentication-service";

    private final UserRepository userRepository;
    private final PasswordHistoryRepository passwordHistoryRepository;
    private final AuthSessionRepository authSessionRepository;
    private final SecretHasher secretHasher;
    private final AuthAuditLogger authAuditLogger;

    PasswordCredentialSupport(
            UserRepository userRepository,
            PasswordHistoryRepository passwordHistoryRepository,
            AuthSessionRepository authSessionRepository,
            SecretHasher secretHasher,
            AuthAuditLogger authAuditLogger
    ) {
        this.userRepository = userRepository;
        this.passwordHistoryRepository = passwordHistoryRepository;
        this.authSessionRepository = authSessionRepository;
        this.secretHasher = secretHasher;
        this.authAuditLogger = authAuditLogger;
    }

    Optional<UserEntity> findUserByIdentifier(String rawIdentifier) {
        if (rawIdentifier == null || rawIdentifier.isBlank()) {
            return Optional.empty();
        }
        if (IdentifierNormalizer.looksLikeEmail(rawIdentifier)) {
            String normalizedEmail = IdentifierNormalizer.normalizeEmail(rawIdentifier);
            return normalizedEmail == null ? Optional.empty() : userRepository.findByEmailNormalized(normalizedEmail);
        }
        String normalizedPhone = IdentifierNormalizer.normalizePhone(rawIdentifier);
        return normalizedPhone == null ? Optional.empty() : userRepository.findByPhoneNormalized(normalizedPhone);
    }

    boolean isTenantOperational(TenantEntity tenant, Instant now) {
        if (tenant == null || tenant.getStatus() != TenantStatus.ACTIVE) {
            return false;
        }
        return tenant.getServiceExpiresAt() == null || tenant.getServiceExpiresAt().isAfter(now);
    }

    void assertNotPasswordReused(
            UserEntity user,
            String rawNewPassword,
            SecurityPolicySet policy,
            UUID actorUserId,
            String auditAction
    ) {
        if (secretHasher.matches(rawNewPassword, user.getPasswordHash())) {
            recordPasswordReuseFailure(user, actorUserId, auditAction);
            throw AuthException.badRequest(
                    "PASSWORD_REUSE",
                    "Mật khẩu mới không được trùng với mật khẩu hiện tại hoặc " + policy.passwordHistorySize() + " mật khẩu gần nhất."
            );
        }

        int historySize = policy.passwordHistorySize();
        if (historySize > 0) {
            List<PasswordHistoryEntity> recentPasswords = passwordHistoryRepository
                    .findByUserIdOrderByCreatedAtDesc(user.getUserId(), PageRequest.of(0, historySize));
            for (PasswordHistoryEntity historyEntry : recentPasswords) {
                if (secretHasher.matches(rawNewPassword, historyEntry.getPasswordHash())) {
                    recordPasswordReuseFailure(user, actorUserId, auditAction);
                    throw AuthException.badRequest(
                            "PASSWORD_REUSE",
                            "Mật khẩu mới không được trùng với " + historySize + " mật khẩu gần nhất."
                    );
                }
            }
        }
    }

    UserEntity applyPasswordUpdate(
            UserEntity user,
            String rawNewPassword,
            boolean mustChangePassword,
            boolean clearLockout,
            String revokeReason,
            Instant now
    ) {
        String encodedNewPassword = secretHasher.hash(rawNewPassword);
        user.setPasswordHash(encodedNewPassword);
        user.setPasswordFailCount(0);
        user.setMustChangePassword(mustChangePassword);
        if (clearLockout) {
            user.setLockedUntil(null);
            if (user.getStatus() == UserStatus.LOCKED) {
                user.setStatus(UserStatus.ACTIVE);
            }
        }
        user.setAuthVersion(user.getAuthVersion() + 1);
        UserEntity savedUser = userRepository.save(user);

        PasswordHistoryEntity history = new PasswordHistoryEntity();
        history.setTenantId(savedUser.getTenantId());
        history.setUserId(savedUser.getUserId());
        history.setPasswordHash(encodedNewPassword);
        passwordHistoryRepository.save(history);

        authSessionRepository.revokeAllActiveByUserId(savedUser.getUserId(), now, revokeReason);
        return savedUser;
    }

    private void recordPasswordReuseFailure(UserEntity user, UUID actorUserId, String auditAction) {
        authAuditLogger.log(
                user.getTenantId(),
                actorUserId,
                user.getUserId(),
                auditAction,
                SOURCE_SERVICE,
                AuditResult.FAILED,
                Map.of("reason", "PASSWORD_REUSE")
        );
    }
}
