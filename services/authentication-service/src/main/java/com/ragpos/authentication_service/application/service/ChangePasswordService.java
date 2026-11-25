package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.application.port.in.ChangePasswordUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.application.service.AuthSessionSupport.ActiveSessionContext;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.service.PasswordPolicyValidator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;

/**
 * Handles FR04/UC06 password changes, password history enforcement, and full session revocation.
 */
@Service
public class ChangePasswordService implements ChangePasswordUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";

    private final SecurityPolicyProvider securityPolicyProvider;
    private final SecretHasher secretHasher;
    private final AuthAuditLogger authAuditLogger;
    private final AuthSessionSupport sessionSupport;
    private final PasswordCredentialSupport passwordCredentialSupport;

    public ChangePasswordService(
            SecurityPolicyProvider securityPolicyProvider,
            SecretHasher secretHasher,
            AuthAuditLogger authAuditLogger,
            AuthSessionSupport sessionSupport,
            PasswordCredentialSupport passwordCredentialSupport
    ) {
        this.securityPolicyProvider = securityPolicyProvider;
        this.secretHasher = secretHasher;
        this.authAuditLogger = authAuditLogger;
        this.sessionSupport = sessionSupport;
        this.passwordCredentialSupport = passwordCredentialSupport;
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
        passwordCredentialSupport.assertNotPasswordReused(
                user,
                command.newPassword(),
                policy,
                user.getUserId(),
                "PASSWORD_CHANGE"
        );

        UserEntity savedUser = passwordCredentialSupport.applyPasswordUpdate(
                user,
                command.newPassword(),
                false,
                false,
                "PASSWORD_CHANGED",
                now
        );

        authAuditLogger.log(
                savedUser.getTenantId(),
                savedUser.getUserId(),
                savedUser.getUserId(),
                "PASSWORD_CHANGE",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of("authVersion", savedUser.getAuthVersion())
        );
    }
}
