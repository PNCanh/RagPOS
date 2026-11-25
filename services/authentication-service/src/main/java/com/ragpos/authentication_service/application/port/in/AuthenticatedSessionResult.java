package com.ragpos.authentication_service.application.port.in;

import java.time.Instant;

/**
 * Issued access and refresh session tokens paired with the resolved user profile.
 */
public record AuthenticatedSessionResult(
        AuthenticatedUserView user,
        String accessToken,
        Instant accessTokenExpiresAt,
        String refreshToken,
        Instant refreshTokenExpiresAt,
        long accessTokenMaxAgeSeconds,
        long refreshTokenMaxAgeSeconds
) {
}
