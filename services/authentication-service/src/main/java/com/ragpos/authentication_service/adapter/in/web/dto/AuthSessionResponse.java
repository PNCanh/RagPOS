package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.AuthenticatedSessionResult;

import java.time.Instant;

public record AuthSessionResponse(
        UserProfileResponse user,
        Instant accessTokenExpiresAt
) {
    public static AuthSessionResponse from(AuthenticatedSessionResult result) {
        return new AuthSessionResponse(
                UserProfileResponse.from(result.user()),
                result.accessTokenExpiresAt()
        );
    }
}
