package com.ragpos.authentication_service.application.port.in;

/**
 * Handles authenticated password changes with policy validation, history checks, and session revocation.
 */
public interface ChangePasswordUseCase {

    void changePassword(ChangePasswordCommand command);

    record ChangePasswordCommand(
            String rawAccessToken,
            String currentPassword,
            String newPassword,
            String confirmNewPassword
    ) {
    }
}
