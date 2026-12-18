package com.ragpos.common.security;

import com.ragpos.common.web.DomainException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Verifies access tokens issued by authentication-service (HS256, same claim names as JjwtTokenProvider).
 */
public class JwtVerifier {

    private static final String CLAIM_USER_ID = "user_id";
    private static final String CLAIM_TENANT_ID = "tenant_id";
    private static final String CLAIM_ROLE = "role";
    private static final String CLAIM_PERMISSIONS = "permissions";
    private static final String CLAIM_SESSION_ID = "sid";
    private static final String CLAIM_USER_AUTH_VERSION = "user_auth_version";
    private static final String CLAIM_TENANT_AUTH_VERSION = "tenant_auth_version";

    /** A verified token: the principal plus the auth-version claims needed for the remote session check. */
    public record VerifiedToken(AuthenticatedPrincipal principal, long userAuthVersion, Long tenantAuthVersion) {
    }

    private final SecretKey signingKey;
    private final String issuer;

    public JwtVerifier(SecurityProperties properties) {
        String secret = properties.getJwtSecret();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("ragpos.security.jwt-secret must be configured with at least 32 bytes");
        }
        this.signingKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.issuer = properties.getJwtIssuer();
    }

    public AuthenticatedPrincipal verify(String token) {
        return verifyToken(token).principal();
    }

    public VerifiedToken verifyToken(String token) {
        if (token == null || token.isBlank()) {
            throw invalid();
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .requireIssuer(issuer)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            String rawUserId = claims.get(CLAIM_USER_ID, String.class);
            String rawRole = claims.get(CLAIM_ROLE, String.class);
            String rawSessionId = claims.get(CLAIM_SESSION_ID, String.class);
            if (rawUserId == null || rawRole == null || rawSessionId == null) {
                throw invalid();
            }
            String rawTenantId = claims.get(CLAIM_TENANT_ID, String.class);
            List<?> rawPermissions = claims.get(CLAIM_PERMISSIONS, List.class);
            List<String> permissions = rawPermissions == null
                    ? Collections.emptyList()
                    : rawPermissions.stream().map(String::valueOf).toList();
            AuthenticatedPrincipal principal = new AuthenticatedPrincipal(
                    UUID.fromString(rawUserId),
                    rawTenantId == null || rawTenantId.isBlank() ? null : UUID.fromString(rawTenantId),
                    rawRole,
                    permissions,
                    UUID.fromString(rawSessionId),
                    false,
                    null
            );
            // Same defaults as authentication-service JjwtTokenProvider.parseAndValidate.
            Number userAuthVersion = claims.get(CLAIM_USER_AUTH_VERSION, Number.class);
            Number tenantAuthVersion = claims.get(CLAIM_TENANT_AUTH_VERSION, Number.class);
            return new VerifiedToken(principal,
                    userAuthVersion == null ? 0L : userAuthVersion.longValue(),
                    tenantAuthVersion == null ? null : tenantAuthVersion.longValue());
        } catch (JwtException | IllegalArgumentException ex) {
            throw invalid();
        }
    }

    private static DomainException invalid() {
        return DomainException.unauthorized("INVALID_TOKEN", "Phiên đăng nhập không hợp lệ hoặc đã hết hạn.");
    }
}
