package com.ragpos.inventory_service;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/** Access tokens shaped like authentication-service issues them, signed with the test secret. */
final class TestTokens {

    static final String SECRET = "test-only-jwt-secret-key-at-least-32-bytes-long";
    static final String INTERNAL_SECRET = "test-internal-secret";

    private TestTokens() {
    }

    static String accessToken(UUID tenantId, UUID userId, String role, List<String> permissions) {
        return Jwts.builder()
                .issuer("ragpos-auth")
                .subject(userId.toString())
                .issuedAt(Date.from(Instant.now()))
                .expiration(Date.from(Instant.now().plusSeconds(600)))
                .claim("user_id", userId.toString())
                .claim("tenant_id", tenantId.toString())
                .claim("role", role)
                .claim("permissions", permissions)
                .claim("sid", UUID.randomUUID().toString())
                .claim("user_auth_version", 0)
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();
    }
}
