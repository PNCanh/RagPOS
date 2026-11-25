package com.ragpos.authentication_service.adapter.in.web.dto;

public record PinSetupResponse(
        String message,
        UserProfileResponse user
) {
}
