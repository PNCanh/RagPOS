package com.ragpos.authentication_service.domain.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Canonical policy keys and default values aligned with SRS sections 3.1 and 5.3.2.11.
 */
public final class SecurityPolicyDefaults {

    public static final String ACCESS_TOKEN_TTL_MINUTES = "auth.access_token_ttl_minutes";
    public static final String REFRESH_TOKEN_TTL_DAYS = "auth.refresh_token_ttl_days";
    public static final String MAX_FAILED_ATTEMPTS = "auth.max_failed_attempts";
    public static final String OTP_TTL_MINUTES = "auth.otp_ttl_minutes";
    public static final String OTP_MAX_ATTEMPTS = "auth.otp_max_attempts";
    public static final String PASSWORD_MIN_LENGTH = "auth.password_min_length";
    public static final String PASSWORD_REQUIRE_UPPERCASE = "auth.password_require_uppercase";
    public static final String PASSWORD_REQUIRE_DIGIT = "auth.password_require_digit";
    public static final String PASSWORD_REQUIRE_SPECIAL = "auth.password_require_special";
    public static final String PASSWORD_HISTORY_SIZE = "auth.password_history_size";

    public static final int DEFAULT_ACCESS_TOKEN_TTL_MINUTES = 15;
    public static final int DEFAULT_REFRESH_TOKEN_TTL_DAYS = 7;
    public static final int DEFAULT_MAX_FAILED_ATTEMPTS = 5;
    public static final int DEFAULT_OTP_TTL_MINUTES = 15;
    public static final int DEFAULT_OTP_MAX_ATTEMPTS = 5;
    public static final int DEFAULT_PASSWORD_MIN_LENGTH = 8;
    public static final boolean DEFAULT_PASSWORD_REQUIRE_UPPERCASE = true;
    public static final boolean DEFAULT_PASSWORD_REQUIRE_DIGIT = true;
    public static final boolean DEFAULT_PASSWORD_REQUIRE_SPECIAL = true;
    public static final int DEFAULT_PASSWORD_HISTORY_SIZE = 5;

    private static final Map<String, Object> DEFAULTS;

    static {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(ACCESS_TOKEN_TTL_MINUTES, DEFAULT_ACCESS_TOKEN_TTL_MINUTES);
        values.put(REFRESH_TOKEN_TTL_DAYS, DEFAULT_REFRESH_TOKEN_TTL_DAYS);
        values.put(MAX_FAILED_ATTEMPTS, DEFAULT_MAX_FAILED_ATTEMPTS);
        values.put(OTP_TTL_MINUTES, DEFAULT_OTP_TTL_MINUTES);
        values.put(OTP_MAX_ATTEMPTS, DEFAULT_OTP_MAX_ATTEMPTS);
        values.put(PASSWORD_MIN_LENGTH, DEFAULT_PASSWORD_MIN_LENGTH);
        values.put(PASSWORD_REQUIRE_UPPERCASE, DEFAULT_PASSWORD_REQUIRE_UPPERCASE);
        values.put(PASSWORD_REQUIRE_DIGIT, DEFAULT_PASSWORD_REQUIRE_DIGIT);
        values.put(PASSWORD_REQUIRE_SPECIAL, DEFAULT_PASSWORD_REQUIRE_SPECIAL);
        values.put(PASSWORD_HISTORY_SIZE, DEFAULT_PASSWORD_HISTORY_SIZE);
        DEFAULTS = Collections.unmodifiableMap(values);
    }

    private SecurityPolicyDefaults() {
    }

    public static Map<String, Object> allDefaults() {
        return DEFAULTS;
    }

    public static SecurityPolicySet defaultPolicySet() {
        return new SecurityPolicySet(
                DEFAULT_ACCESS_TOKEN_TTL_MINUTES,
                DEFAULT_REFRESH_TOKEN_TTL_DAYS,
                DEFAULT_MAX_FAILED_ATTEMPTS,
                DEFAULT_OTP_TTL_MINUTES,
                DEFAULT_OTP_MAX_ATTEMPTS,
                DEFAULT_PASSWORD_MIN_LENGTH,
                DEFAULT_PASSWORD_REQUIRE_UPPERCASE,
                DEFAULT_PASSWORD_REQUIRE_DIGIT,
                DEFAULT_PASSWORD_REQUIRE_SPECIAL,
                DEFAULT_PASSWORD_HISTORY_SIZE
        );
    }
}
