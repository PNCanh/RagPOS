package com.ragpos.payment_service;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

final class TestTokens {

    static final String SECRET = "test-only-jwt-secret-key-at-least-32-bytes-long";
    static final String INTERNAL_SECRET = "test-internal-secret";
    static final String WEBHOOK_SECRET = "test-webhook-secret";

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

    static String hmac(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}
