package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.RecoveryChallengeEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.RecoveryChallengeRepository;
import com.ragpos.authentication_service.adapter.out.persistence.repository.TenantRepository;
import com.ragpos.authentication_service.application.port.in.PasswordRecoveryUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.application.port.out.OtpDeliveryPort;
import com.ragpos.authentication_service.application.port.out.OtpGenerator;
import com.ragpos.authentication_service.application.port.out.SecretHasher;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.RecoveryChannel;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import com.ragpos.authentication_service.domain.model.UserStatus;
import com.ragpos.authentication_service.domain.service.IdentifierNormalizer;
import com.ragpos.authentication_service.domain.service.PasswordPolicyValidator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Implements FR03/UC04 owner self-service password recovery using console-delivered 6-digit OTP challenges.
 */
@Service
public class PasswordRecoveryService implements PasswordRecoveryUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";
    private static final Pattern SIX_DIGIT_OTP = Pattern.compile("^[0-9]{6}$");

    private final TenantRepository tenantRepository;
    private final RecoveryChallengeRepository recoveryChallengeRepository;
    private final SecurityPolicyProvider securityPolicyProvider;
    private final SecretHasher secretHasher;
    private final OtpGenerator otpGenerator;
    private final OtpDeliveryPort otpDeliveryPort;
    private final AuthAuditLogger authAuditLogger;
    private final PasswordCredentialSupport passwordCredentialSupport;

    public PasswordRecoveryService(
            TenantRepository tenantRepository,
            RecoveryChallengeRepository recoveryChallengeRepository,
            SecurityPolicyProvider securityPolicyProvider,
            SecretHasher secretHasher,
            OtpGenerator otpGenerator,
            OtpDeliveryPort otpDeliveryPort,
            AuthAuditLogger authAuditLogger,
            PasswordCredentialSupport passwordCredentialSupport
    ) {
        this.tenantRepository = tenantRepository;
        this.recoveryChallengeRepository = recoveryChallengeRepository;
        this.securityPolicyProvider = securityPolicyProvider;
        this.secretHasher = secretHasher;
        this.otpGenerator = otpGenerator;
        this.otpDeliveryPort = otpDeliveryPort;
        this.authAuditLogger = authAuditLogger;
        this.passwordCredentialSupport = passwordCredentialSupport;
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public void requestPasswordRecovery(ForgotPasswordCommand command) {
        String identifier = command.identifier() == null ? "" : command.identifier().trim();
        if (identifier.isEmpty()) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Vui lòng nhập email hoặc số điện thoại.",
                    Map.of("identifier", "Vui lòng nhập email hoặc số điện thoại.")
            );
        }

        Instant now = Instant.now();
        UserEntity user = passwordCredentialSupport.findUserByIdentifier(identifier).orElse(null);
        if (!isOwnerEligibleForRecovery(user, now)) {
            authAuditLogger.log(
                    user == null ? null : user.getTenantId(),
                    user == null ? null : user.getUserId(),
                    user == null ? null : user.getUserId(),
                    "PASSWORD_RECOVERY_REQUEST",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", user == null ? "ACCOUNT_NOT_FOUND" : "NOT_ELIGIBLE_OWNER")
            );
            return;
        }

        // BR-FR03-04: invalidate any prior unused OTP challenges for this user before issuing a new one.
        List<RecoveryChallengeEntity> priorUnused = recoveryChallengeRepository
                .findByTenantIdAndUserIdAndUsedAtIsNull(user.getTenantId(), user.getUserId());
        if (!priorUnused.isEmpty()) {
            priorUnused.forEach(challenge -> challenge.setUsedAt(now));
            recoveryChallengeRepository.saveAll(priorUnused);
        }

        boolean byEmail = IdentifierNormalizer.looksLikeEmail(identifier);
        RecoveryChannel channel = byEmail ? RecoveryChannel.EMAIL : RecoveryChannel.SMS;
        String destination = byEmail
                ? (user.getEmailNormalized() != null ? user.getEmailNormalized() : IdentifierNormalizer.normalizeEmail(identifier))
                : (user.getPhoneNormalized() != null ? user.getPhoneNormalized() : IdentifierNormalizer.normalizePhone(identifier));

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        String rawOtp = otpGenerator.generateNumericOtp();
        Instant expiresAt = now.plus(policy.otpTtlMinutes(), ChronoUnit.MINUTES);

        RecoveryChallengeEntity challenge = new RecoveryChallengeEntity();
        challenge.setTenantId(user.getTenantId());
        challenge.setUserId(user.getUserId());
        challenge.setChannel(channel);
        challenge.setDestination(destination);
        challenge.setCodeHash(secretHasher.hash(rawOtp));
        challenge.setExpiresAt(expiresAt);
        challenge.setAttemptCount(0);
        recoveryChallengeRepository.save(challenge);

        otpDeliveryPort.deliverOtp(channel, destination, rawOtp, expiresAt, user.getTenantId(), user.getUserId());

        authAuditLogger.log(
                user.getTenantId(),
                user.getUserId(),
                user.getUserId(),
                "PASSWORD_RECOVERY_REQUEST",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of(
                        "channel", channel.name(),
                        "destination", maskDestination(destination)
                )
        );
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public void resetPasswordWithOtp(ResetPasswordCommand command) {
        String identifier = command.identifier() == null ? "" : command.identifier().trim();
        String otp = command.otp() == null ? "" : command.otp().trim();
        String newPassword = command.newPassword();
        String confirmNewPassword = command.confirmNewPassword();

        if (identifier.isEmpty()) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Vui lòng nhập email hoặc số điện thoại.",
                    Map.of("identifier", "Vui lòng nhập email hoặc số điện thoại.")
            );
        }
        if (!SIX_DIGIT_OTP.matcher(otp).matches()) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Mã OTP phải gồm đúng 6 chữ số.",
                    Map.of("otp", "Mã OTP phải gồm đúng 6 chữ số.")
            );
        }
        if (newPassword == null || newPassword.isEmpty()) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Vui lòng nhập mật khẩu mới.",
                    Map.of("newPassword", "Vui lòng nhập mật khẩu mới.")
            );
        }
        if (!newPassword.equals(confirmNewPassword)) {
            throw AuthException.badRequest(
                    "VALIDATION_ERROR",
                    "Xác nhận mật khẩu mới không khớp.",
                    Map.of("confirmNewPassword", "Xác nhận mật khẩu mới không khớp.")
            );
        }

        Instant now = Instant.now();
        UserEntity user = passwordCredentialSupport.findUserByIdentifier(identifier).orElse(null);
        if (!isOwnerEligibleForRecovery(user, now)) {
            authAuditLogger.log(
                    user == null ? null : user.getTenantId(),
                    user == null ? null : user.getUserId(),
                    user == null ? null : user.getUserId(),
                    "PASSWORD_RECOVERY_RESET",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "INVALID_OR_EXPIRED_OTP")
            );
            throw AuthException.badRequest(
                    "INVALID_OR_EXPIRED_OTP",
                    "Thông tin xác thực OTP không hợp lệ hoặc đã hết hạn."
            );
        }

        RecoveryChallengeEntity challenge = recoveryChallengeRepository
                .findFirstByTenantIdAndUserIdAndUsedAtIsNullOrderByCreatedAtDesc(user.getTenantId(), user.getUserId())
                .orElseThrow(() -> {
                    authAuditLogger.log(
                            user.getTenantId(),
                            user.getUserId(),
                            user.getUserId(),
                            "PASSWORD_RECOVERY_RESET",
                            SOURCE_SERVICE,
                            AuditResult.FAILED,
                            Map.of("reason", "NO_ACTIVE_CHALLENGE")
                    );
                    return AuthException.badRequest(
                            "INVALID_OR_EXPIRED_OTP",
                            "Không tìm thấy mã OTP khôi phục còn hiệu lực. Vui lòng yêu cầu mã mới."
                    );
                });

        if (!challenge.getExpiresAt().isAfter(now)) {
            challenge.setUsedAt(now);
            recoveryChallengeRepository.save(challenge);
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    user.getUserId(),
                    "PASSWORD_RECOVERY_RESET",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "OTP_EXPIRED")
            );
            throw AuthException.badRequest("OTP_EXPIRED", "Mã OTP đã hết hạn. Vui lòng yêu cầu mã mới.");
        }

        SecurityPolicySet policy = securityPolicyProvider.loadPolicies();
        if (challenge.getAttemptCount() >= policy.otpMaxAttempts()) {
            challenge.setUsedAt(now);
            recoveryChallengeRepository.save(challenge);
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    user.getUserId(),
                    "PASSWORD_RECOVERY_RESET",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "OTP_MAX_ATTEMPTS")
            );
            throw AuthException.badRequest(
                    "OTP_MAX_ATTEMPTS",
                    "Mã OTP đã vượt quá số lần thử cho phép. Vui lòng yêu cầu mã mới."
            );
        }

        if (!secretHasher.matches(otp, challenge.getCodeHash())) {
            int nextAttempts = challenge.getAttemptCount() + 1;
            challenge.setAttemptCount(nextAttempts);
            if (nextAttempts >= policy.otpMaxAttempts()) {
                challenge.setUsedAt(now);
                recoveryChallengeRepository.save(challenge);
                authAuditLogger.log(
                        user.getTenantId(),
                        user.getUserId(),
                        user.getUserId(),
                        "PASSWORD_RECOVERY_RESET",
                        SOURCE_SERVICE,
                        AuditResult.FAILED,
                        Map.of("reason", "OTP_MAX_ATTEMPTS", "attemptCount", nextAttempts)
                );
                throw AuthException.badRequest(
                        "OTP_MAX_ATTEMPTS",
                        "Bạn đã nhập sai mã OTP quá số lần quy định. Vui lòng yêu cầu mã mới."
                );
            }

            recoveryChallengeRepository.save(challenge);
            authAuditLogger.log(
                    user.getTenantId(),
                    user.getUserId(),
                    user.getUserId(),
                    "PASSWORD_RECOVERY_RESET",
                    SOURCE_SERVICE,
                    AuditResult.FAILED,
                    Map.of("reason", "INVALID_OTP", "attemptCount", nextAttempts)
            );
            throw AuthException.badRequest(
                    "INVALID_OTP",
                    "Mã OTP không chính xác.",
                    Map.of("otp", "Mã OTP không chính xác.")
            );
        }

        PasswordPolicyValidator.requireValidPassword(newPassword, policy);
        passwordCredentialSupport.assertNotPasswordReused(
                user,
                newPassword,
                policy,
                user.getUserId(),
                "PASSWORD_RECOVERY_RESET"
        );

        challenge.setUsedAt(now);
        recoveryChallengeRepository.save(challenge);

        UserEntity savedUser = passwordCredentialSupport.applyPasswordUpdate(
                user,
                newPassword,
                false,
                true,
                "PASSWORD_RESET",
                now
        );

        authAuditLogger.log(
                savedUser.getTenantId(),
                savedUser.getUserId(),
                savedUser.getUserId(),
                "PASSWORD_RECOVERY_RESET",
                SOURCE_SERVICE,
                AuditResult.SUCCEEDED,
                Map.of(
                        "channel", challenge.getChannel().name(),
                        "authVersion", savedUser.getAuthVersion()
                )
        );
    }

    private boolean isOwnerEligibleForRecovery(UserEntity user, Instant now) {
        if (user == null || user.getRoleCode() != RoleCode.OWNER || user.getStatus() == UserStatus.DISABLED) {
            return false;
        }
        if (user.getTenantId() == null) {
            return false;
        }
        TenantEntity tenant = tenantRepository.findById(user.getTenantId()).orElse(null);
        return passwordCredentialSupport.isTenantOperational(tenant, now);
    }

    private static String maskDestination(String destination) {
        if (destination == null || destination.isEmpty()) {
            return "***";
        }
        int atIndex = destination.indexOf('@');
        if (atIndex > 1) {
            return destination.charAt(0) + "***" + destination.substring(atIndex);
        }
        if (destination.length() > 4) {
            return "***" + destination.substring(destination.length() - 4);
        }
        return "***";
    }
}
