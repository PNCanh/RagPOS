package com.ragpos.api_gateway.security;

import com.ragpos.api_gateway.configuration.GatewayProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Component;

/**
 * Validates HS256 JWT access tokens issued by {@code authentication-service}.
 */
@Component
public class GatewayJwtValidator {

	private static final String CLAIM_USER_ID = "user_id";
	private static final String CLAIM_TENANT_ID = "tenant_id";
	private static final String CLAIM_ROLE = "role";
	private static final String CLAIM_PERMISSIONS = "permissions";
	private static final String CLAIM_SESSION_ID = "sid";
	private static final String CLAIM_USER_AUTH_VERSION = "user_auth_version";
	private static final String CLAIM_TENANT_AUTH_VERSION = "tenant_auth_version";

	private final String issuer;
	private final SecretKey signingKey;

	public GatewayJwtValidator(GatewayProperties properties) {
		this.issuer = properties.getJwt().getIssuer();
		String secret = properties.getJwt().getSecret();
		byte[] secretBytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
		if (properties.getAuth().isEnabled() && secretBytes.length < 32) {
			throw new IllegalStateException("ragpos.gateway.jwt.secret must be configured with at least 32 bytes");
		}
		this.signingKey = secretBytes.length >= 32 ? Keys.hmacShaKeyFor(secretBytes) : null;
	}

	public ParsedTokenClaims parseAndValidate(String token) {
		if (signingKey == null || token == null || token.isBlank()) {
			throw new InvalidGatewayTokenException("Missing or invalid access token.");
		}
		try {
			Claims claims = Jwts.parser()
					.verifyWith(signingKey)
					.requireIssuer(issuer)
					.build()
					.parseSignedClaims(token)
					.getPayload();

			String rawUserId = claims.get(CLAIM_USER_ID, String.class);
			String rawSessionId = claims.get(CLAIM_SESSION_ID, String.class);
			String rawRole = claims.get(CLAIM_ROLE, String.class);
			Number userAuthVersion = claims.get(CLAIM_USER_AUTH_VERSION, Number.class);
			if (isBlank(rawUserId) || isBlank(rawSessionId) || isBlank(rawRole)
					|| userAuthVersion == null || userAuthVersion.longValue() < 0) {
				throw new InvalidGatewayTokenException("Token is missing required identity claims.");
			}

			UUID userId = UUID.fromString(rawUserId);
			UUID sessionId = UUID.fromString(rawSessionId);
			String rawTenantId = claims.get(CLAIM_TENANT_ID, String.class);
			UUID tenantId = isBlank(rawTenantId) ? null : UUID.fromString(rawTenantId);

			Number tenantAuthVersion = claims.get(CLAIM_TENANT_AUTH_VERSION, Number.class);
			Long resolvedTenantAuthVersion = tenantAuthVersion == null ? null : tenantAuthVersion.longValue();

			List<?> rawPermissions = claims.get(CLAIM_PERMISSIONS, List.class);
			List<String> permissions = rawPermissions == null
					? List.of()
					: rawPermissions.stream().map(String::valueOf).toList();

			return new ParsedTokenClaims(
					userId,
					tenantId,
					rawRole.trim(),
					permissions,
					sessionId,
					userAuthVersion.longValue(),
					resolvedTenantAuthVersion
			);
		} catch (JwtException | IllegalArgumentException ex) {
			throw new InvalidGatewayTokenException("Access token validation failed.", ex);
		}
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	public record ParsedTokenClaims(
			UUID userId,
			UUID tenantId,
			String role,
			List<String> permissions,
			UUID sessionId,
			long userAuthVersion,
			Long tenantAuthVersion
	) {
	}
}
