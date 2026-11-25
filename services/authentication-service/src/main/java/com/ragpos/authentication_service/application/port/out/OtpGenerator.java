package com.ragpos.authentication_service.application.port.out;

/**
 * Generates numeric one-time passcodes for self-service recovery challenges.
 */
public interface OtpGenerator {

    String generateNumericOtp();
}
