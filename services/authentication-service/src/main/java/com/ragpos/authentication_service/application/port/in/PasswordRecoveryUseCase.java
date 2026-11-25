package com.ragpos.authentication_service.application.port.in;

/**
 * Use case for FR03/UC04 owner self-service password recovery via OTP.
 */
public interface PasswordRecoveryUseCase {

    void requestPasswordRecovery(ForgotPasswordCommand command);

    void resetPasswordWithOtp(ResetPasswordCommand command);

    record ForgotPasswordCommand(String identifier) {
    }

    record ResetPasswordCommand(
            String identifier,
            String otp,
            String newPassword,
            String confirmNewPassword
    ) {
    }
}
