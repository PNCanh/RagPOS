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
        @Min(value = 0, message = "userAuthVersion must be >= 0.")
        long userAuthVersion,
        @Min(value = 0, message = "tenantAuthVersion must be >= 0.")
        Long tenantAuthVersion
) {
}
