package com.ragpos.api_gateway.security;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/**
 * Standard JSON error payload aligned with {@code authentication-service}.
 */
public record ApiErrorResponse(
		Instant timestamp,
		int status,
		String code,
		String message,
		Map<String, String> fieldErrors
) {
	public static void writeError(
			HttpServletResponse response,
			ObjectMapper objectMapper,
			int status,
			String code,
			String message
	) throws IOException {
		response.setStatus(status);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.setContentType("application/json;charset=UTF-8");
		ApiErrorResponse payload = new ApiErrorResponse(Instant.now(), status, code, message, Map.of());
		response.getWriter().write(objectMapper.writeValueAsString(payload));
	}
}
