package com.ragpos.report_service.security;

import java.util.Set;
import java.util.UUID;

/**
 * Authenticated user principal populated from trusted API Gateway identity headers.
 */
public record GatewayAuthenticatedUser(
		UUID userId,
		UUID tenantId,
		String role,
		UUID sessionId,
		Set<String> permissions
) {
}
