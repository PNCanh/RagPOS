package com.ragpos.authentication_service.adapter.out.security;

import com.ragpos.authentication_service.application.port.out.OtpGenerator;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/**
 * Generates 6-digit numeric OTP codes using {@link SecureRandom}.
 */
@Component
public class SecureOtpGenerator implements OtpGenerator {

    private static final int OTP_BOUND = 1_000_000;
    private final SecureRandom secureRandom = new SecureRandom();

    @Override
    public String generateNumericOtp() {
        return String.format("%06d", secureRandom.nextInt(OTP_BOUND));
    }
}
