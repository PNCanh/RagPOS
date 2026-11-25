package com.ragpos.authentication_service.domain.model;

/**
 * Typed view of system security policy settings managed in {@code security_policies}.
 */
public record SecurityPolicySet(
        int accessTokenTtlMinutes,
        int refreshTokenTtlDays,
        int maxFailedAttempts,
        int otpTtlMinutes,
        int otpMaxAttempts,
        int passwordMinLength,
        boolean passwordRequireUppercase,
        boolean passwordRequireDigit,
        boolean passwordRequireSpecial,
        int passwordHistorySize
) {
}
