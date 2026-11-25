package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.PasswordHistoryEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthSessionRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.PasswordHistoryRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.UserRepository;
import com.ragpos.authentication_service.application.port.in.ChangePasswordUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.service.PasswordPolicyValidator;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Handles FR04/UC06 password changes, password history enforcement, and full session revocation.
 */
@Service
public class ChangePasswordService implements ChangePasswordUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";

    private final UserRepository userRepository;
    private final PasswordHistoryRepository passwordHistoryRepository;
    private final AuthSessionRepository authSessionRepository;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final SecretHasher secretHasher;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;

    public ChangePasswordService(
            UserRepository userRepository,
            PasswordHistoryRepository passwordHistoryRepository,
            AuthSessionRepository authSessionRepository,
            SecurityPolicyProvider securityPolicyProvider,
            SecretHasher secretHasher,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport
    ) {
        this.userRepository = userRepository;
        this.passwordHistoryRepository = passwordHistoryRepository;
        this.authSessionRepository = authSessionRepository;
        this.securityPolicyProvider = securityPolicyProvider;
        this.secretHasher = secretHasher;
        this.authAuditLogger = authAuditLogger;
        this.sessionSupport = sessionSupport;
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public void changePassword(ChangePasswordCommand command) {
        Instant now = Instant.now();
        ActiveSessionContext caller = sessionSupport.requireActiveSession(command.rawAccessToken(), now);
        UserEntity user = caller.user();

        if (command.currentPassword() == null || command.currentPassword().isEmpty()) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Vui lòng nhập mật khẩu hiện tại.",
                    Map.of("currentPassword", "Vui lòng nhập mật khẩu hiện tại.")
            );
        }
        if (command.newPassword() == null || command.newPassword().isEmpty()) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Vui lòng nhập mật khẩu mới.",
                    Map.of("newPassword", "Vui lòng nhập mật khẩu mới.")
            );
        }
        if (!command.newPassword().equals(command.confirmNewPassword())) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Xác nhận mật khẩu mới không khớp.",
                    Map.of("confirmNewPassword", "Xác nhận mật khẩu mới không khớp.")
            );
        }

        if (!secretHasher.matches(command.currentPassword(), user.getPasswordHash())) {
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    user.getUserId(),
                    "PASSWORD_CHANGE",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "INVALID_CURRENT_PASSWORD")
            );
            throw AuthException.badRequest(
                    "INVALID_CURRENT_PASSWORD",
                    "Mật khẩu hiện tại không chính xác.",
                    Map.of("currentPassword", "Mật khẩu hiện tại không chính xác.")
            );
        }

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        PasswordPolicyValidator.requireValidPassword(command.newPassword(), policy);

        if (secretHasher.matches(command.newPassword(), user.getPasswordHash())) {
            recordPasswordReuseFailure(user);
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
                if (secretHasher.matches(command.newPassword(), historyEntry.getPasswordHash())) {
                    recordPasswordReuseFailure(user);
                    throw AuthException.badRequest(
                            "PASSWORD_REUSE",
                            "Mật khẩu mới không được trùng với " + historySize + " mật khẩu gần nhất."
                    );
                }
            }
        }

        String encodedNewPassword = secretHasher.hash(command.newPassword());
        user.setPasswordHash(encodedNewPassword);
        user.setPasswordFailCount(0);
        user.setMustChangePassword(false);
        user.setAuthVersion(user.getAuthVersion() + 1);
        userRepository.save(user);

        PasswordHistoryEntity history = new PasswordHistoryEntity();
        history.setTenantId(user.getTenantId());
        history.setUserId(user.getUserId());
        history.setPasswordHash(encodedNewPassword);
        passwordHistoryRepository.save(history);

        authSessionRepository.revokeAllActiveByUserId(user.getUserId(), now, "PASSWORD_CHANGED");

        authAuditLogger.log(
                user.getTenantId(),
                user.getUserId(),
                user.getUserId(),
                "PASSWORD_CHANGE",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("authVersion", user.getAuthVersion())
        );
    }

    private void recordPasswordReuseFailure(UserEntity user) {
        authAuditLogger.log(
                user.getTenantId(),
                user.getUserId(),
                user.getUserId(),
                "PASSWORD_CHANGE",
                SOURCE_SERVICE,
                AuditResult.FAILED,
                Map.of("reason", "PASSWORD_REUSE")
        );
    }
}
