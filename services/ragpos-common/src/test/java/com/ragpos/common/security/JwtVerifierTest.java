package com.ragpos.common.security;

import com.ragpos.common.web.DomainException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtVerifierTest {

    private static final String SECRET = "test-only-jwt-secret-key-at-least-32-bytes-long";

    private SecurityProperties properties() {
        SecurityProperties props = new SecurityProperties();
        props.setJwtSecret(SECRET);
        props.setJwtIssuer("ragpos-auth");
        return props;
    }

    private String token(String issuer, UUID tenantId) {
        var builder = Jwts.builder()
                .issuer(issuer)
                .subject("u")
                .issuedAt(Date.from(Instant.now()))
                .expiration(Date.from(Instant.now().plusSeconds(60)))
                .claim("user_id", UUID.randomUUID().toString())
                .claim("role", "OWNER")
                .claim("permissions", List.of("sales.order.create"))
                .claim("sid", UUID.randomUUID().toString());
        if (tenantId != null) {
            builder.claim("tenant_id", tenantId.toString());
        }
        return builder.signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256).compact();
    }

    @Test
    void acceptsTokenIssuedByAuthService() {
        UUID tenantId = UUID.randomUUID();
        AuthenticatedPrincipal principal = new JwtVerifier(properties()).verify(token("ragpos-auth", tenantId));

        assertThat(principal.tenantId()).isEqualTo(tenantId);
        assertThat(principal.role()).isEqualTo("OWNER");
        assertThat(principal.hasPermission("sales.order.create")).isTrue();
        assertThat(principal.hasPermission("report.view")).isFalse();
        assertThat(principal.internal()).isFalse();
    }

    @Test
    void rejectsWrongIssuerAndGarbage() {
        JwtVerifier verifier = new JwtVerifier(properties());
        assertThatThrownBy(() -> verifier.verify(token("someone-else", null))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> verifier.verify("not-a-token")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> verifier.verify(null)).isInstanceOf(DomainException.class);
    }
}
