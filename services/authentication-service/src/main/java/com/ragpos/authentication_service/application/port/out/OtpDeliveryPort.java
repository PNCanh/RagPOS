package com.ragpos.authentication_service.application.port.out;

import com.ragpos.authentication_service.domain.model.RecoveryChannel;

import java.time.Instant;
import java.util.UUID;

/**
 * Delivers password recovery OTP challenges to an external channel (console log in local/dev).
 */
public interface OtpDeliveryPort {

    void deliverOtp(
            RecoveryChannel channel,
            String destination,
            String otpCode,
            Instant expiresAt,
            UUID tenantId,
            UUID userId
    );
}
