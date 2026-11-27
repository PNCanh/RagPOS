package com.ragpos.authentication_service.application.port.in;

import java.util.List;
import java.util.UUID;

/**
 * Handles Quick PIN onboarding setup, POS staff listing, and Quick PIN shift authentication.
 */
public interface PinAuthenticationUseCase {

    List<PosStaffSummary> listPosStaff(String rawAccessToken);

    AuthenticatedUserView setupPin(SetupPinCommand command);

    AuthenticatedSessionResult loginWithPin(LoginPinCommand command);

    record SetupPinCommand(
            String rawAccessToken,
            String pin,
            String confirmPin
    ) {
    }

    record LoginPinCommand(
            String rawAccessToken,
            UUID tenantId,
            UUID userId,
            String pin
    ) {
    }
}
