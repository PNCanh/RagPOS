package com.ragpos.authentication_service.domain.model;

import java.util.Collections;
import java.util.Map;

/**
 * Domain exception carrying a machine-readable error code and HTTP status hint.
 */
public class AuthException extends RuntimeException {

    private final String errorCode;
    private final int httpStatus;
    private final Map<String, String> fieldErrors;

    public AuthException(String errorCode, int httpStatus, String message) {
        this(errorCode, httpStatus, message, Collections.emptyMap());
    }

    public AuthException(
            String errorCode,
            int httpStatus,
            String message,
            Map<String, String> fieldErrors
    ) {
        super(message);
        this.errorCode = errorCode;
        this.httpStatus = httpStatus;
        this.fieldErrors = fieldErrors == null ? Collections.emptyMap() : Map.copyOf(fieldErrors);
    }

    public String getErrorCode() {
        return errorCode;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public Map<String, String> getFieldErrors() {
        return fieldErrors;
    }

    public static AuthException badRequest(String errorCode, String message) {
        return new AuthException(errorCode, 400, message);
    }

    public static AuthException badRequest(String errorCode, String message, Map<String, String> fieldErrors) {
        return new AuthException(errorCode, 400, message, fieldErrors);
    }

    public static AuthException unauthorized(String errorCode, String message) {
        return new AuthException(errorCode, 401, message);
    }

    public static AuthException forbidden(String errorCode, String message) {
        return new AuthException(errorCode, 403, message);
    }

    public static AuthException notFound(String errorCode, String message) {
        return new AuthException(errorCode, 404, message);
    }

    public static AuthException conflict(String errorCode, String message) {
        return new AuthException(errorCode, 409, message);
    }

    public static AuthException conflict(String errorCode, String message, Map<String, String> fieldErrors) {
        return new AuthException(errorCode, 409, message, fieldErrors);
    }
}
