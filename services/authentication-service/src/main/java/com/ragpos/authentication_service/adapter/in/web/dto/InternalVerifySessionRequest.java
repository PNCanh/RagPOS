package com.ragpos.authentication_service.adapter.in.web.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record InternalVerifySessionRequest(
        @NotNull(message = "sessionId is required.")
        UUID sessionId,
        @NotNull(message = "userId is required.")
        UUID userId,
        UUID tenantId,
        @NotNull(message = "userAuthVersion is required.")
        @Min(value = 0, message = "userAuthVersion must be >= 0.")
        Long userAuthVersion,
        @Min(value = 0, message = "tenantAuthVersion must be >= 0.")
        Long tenantAuthVersion
) {
}
