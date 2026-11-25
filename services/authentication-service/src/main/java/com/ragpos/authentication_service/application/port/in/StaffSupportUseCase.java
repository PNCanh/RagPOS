package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.UserStatus;

import java.util.UUID;

/**
 * Use case for FR03/UC05 staff account unlock, temporary password reset, and PIN reset.
 */
public interface StaffSupportUseCase {

    StaffSupportResult unlockStaff(String rawAccessToken, UUID targetUserId);

    StaffSupportResult resetStaffPassword(ResetStaffPasswordCommand command);

    StaffSupportResult resetStaffPin(String rawAccessToken, UUID targetUserId);

    record ResetStaffPasswordCommand(
            String rawAccessToken,
            UUID targetUserId,
            String temporaryPassword,
            String confirmTemporaryPassword
    ) {
    }

    record StaffSupportResult(
            UUID userId,
            String fullName,
            RoleCode roleCode,
            UserStatus status,
            boolean mustChangePassword,
            boolean mustSetupPin,
            boolean pinLocked,
            String message
    ) {
    }
}
