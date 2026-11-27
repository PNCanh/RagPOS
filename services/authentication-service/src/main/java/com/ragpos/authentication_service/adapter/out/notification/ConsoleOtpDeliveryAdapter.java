package com.ragpos.authentication_service.adapter.out.notification;

import com.ragpos.authentication_service.application.port.out.OtpDeliveryPort;
import com.ragpos.authentication_service.domain.model.RecoveryChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/**
 * Local/QA OTP delivery adapter that prints recovery OTPs to application logs instead of real SMS/Email.
 */
@Component
@Profile({"local", "dev", "test"})
public class ConsoleOtpDeliveryAdapter implements OtpDeliveryPort {

    private static final Logger log = LoggerFactory.getLogger(ConsoleOtpDeliveryAdapter.class);

    @Override
    public void deliverOtp(
            RecoveryChannel channel,
            String destination,
            String otpCode,
            Instant expiresAt,
            UUID tenantId,
            UUID userId
    ) {
        log.info(
                "[CONSOLE OTP DELIVERY] channel={} destination={} otp={} expiresAt={} tenantId={} userId={}",
                channel,
                destination,
                otpCode,
                expiresAt,
                tenantId,
                userId
        );
    }
}
