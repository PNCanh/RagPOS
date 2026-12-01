package com.ragpos.common.web;

import java.time.Instant;
import java.util.Map;

/** JSON body returned for every failed request. */
public record ApiErrorResponse(
        int status,
        String errorCode,
        String message,
        Map<String, String> fieldErrors,
        Instant timestamp
) {
    public static ApiErrorResponse of(DomainException ex) {
        return new ApiErrorResponse(ex.getStatus().value(), ex.getErrorCode(), ex.getMessage(), ex.getFieldErrors(), Instant.now());
    }

    public static ApiErrorResponse of(int status, String errorCode, String message, Map<String, String> fieldErrors) {
        return new ApiErrorResponse(status, errorCode, message, fieldErrors, Instant.now());
    }
}
