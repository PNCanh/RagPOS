package com.ragpos.report_service.security;

import java.time.Instant;
import java.util.Map;

/**
 * Standard JSON error payload aligned with {@code authentication-service} and {@code api-gateway}.
 */
public record ApiErrorResponse(
		Instant timestamp,
		int status,
		String code,
		String message,
		Map<String, String> fieldErrors
) {
}
