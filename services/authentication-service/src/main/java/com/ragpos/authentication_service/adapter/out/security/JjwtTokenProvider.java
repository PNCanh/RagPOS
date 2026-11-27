package com.ragpos.authentication_service.adapter.out.security;

import com.ragpos.authentication_service.application.port.out.JwtTokenProvider;
import com.ragpos.authentication_service.configuration.AuthProperties;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.RoleCode;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.UUID;

@Component
public class JjwtTokenProvider implements JwtTokenProvider {

    private static final String CLAIM_USER_ID = "user_id";
    private static final String CLAIM_TENANT_ID = "tenant_id";
    private static final String CLAIM_ROLE = "role";
    private static final String CLAIM_PERMISSIONS = "permissions";
    private static final String CLAIM_SESSION_ID = "sid";
    private static final String CLAIM_USER_AUTH_VERSION = "user_auth_version";
    private static final String CLAIM_TENANT_AUTH_VERSION = "tenant_auth_version";

    private final AuthProperties authProperties;
    private final SecretKey signingKey;

    public JjwtTokenProvider(AuthProperties authProperties) {
        this.authProperties = authProperties;
        String secret = authProperties.getJwt().getSecret();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("auth.jwt.secret must be configured with at least 32 bytes");
        }
        this.signingKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public IssuedAccessToken issueAccessToken(AccessTokenClaims claims, Instant issuedAt, Instant expiresAt) {
        var builder = Jwts.builder()
                .issuer(authProperties.getJwt().getIssuer())
                .subject(claims.userId().toString())
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiresAt))
                .claim(CLAIM_USER_ID, claims.userId().toString())
                .claim(CLAIM_ROLE, claims.role().name())
                .claim(CLAIM_PERMISSIONS, claims.permissions() == null ? List.of() : claims.permissions())
                .claim(CLAIM_SESSION_ID, claims.sessionId().toString())
                .claim(CLAIM_USER_AUTH_VERSION, claims.userAuthVersion());

        if (claims.tenantId() != null) {
            builder.claim(CLAIM_TENANT_ID, claims.tenantId().toString());
        }
        if (claims.tenantAuthVersion() != null) {
            builder.claim(CLAIM_TENANT_AUTH_VERSION, claims.tenantAuthVersion());
        }

        String token = builder.signWith(signingKey, Jwts.SIG.HS256).compact();
        return new IssuedAccessToken(token, expiresAt);
    }

    @Override
    public AccessTokenClaims parseAndValidate(String token) {
        if (token == null || token.isBlank()) {
            throw AuthException.unauthorized("INVALID_TOKEN", "Phiên đăng nhập không hợp lệ hoặc đã hết hạn.");
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .requireIssuer(authProperties.getJwt().getIssuer())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            String rawUserId = claims.get(CLAIM_USER_ID, String.class);
            String rawRole = claims.get(CLAIM_ROLE, String.class);
            String rawSessionId = claims.get(CLAIM_SESSION_ID, String.class);
            if (rawUserId == null || rawUserId.isBlank()
                    || rawRole == null || rawRole.isBlank()
                    || rawSessionId == null || rawSessionId.isBlank()) {
                throw AuthException.unauthorized("INVALID_TOKEN", "Phiên đăng nhập không hợp lệ hoặc đã hết hạn.");
            }

            UUID userId = UUID.fromString(rawUserId);
            String rawTenantId = claims.get(CLAIM_TENANT_ID, String.class);
            UUID tenantId = (rawTenantId == null || rawTenantId.isBlank()) ? null : UUID.fromString(rawTenantId);
            RoleCode role = RoleCode.valueOf(rawRole);
            List<?> rawPermissions = claims.get(CLAIM_PERMISSIONS, List.class);
            List<String> permissions = rawPermissions == null
                    ? Collections.emptyList()
                    : rawPermissions.stream().map(String::valueOf).toList();
            UUID sessionId = UUID.fromString(rawSessionId);
            Number userAuthVersionNum = claims.get(CLAIM_USER_AUTH_VERSION, Number.class);
            Number tenantAuthVersionNum = claims.get(CLAIM_TENANT_AUTH_VERSION, Number.class);

            return new AccessTokenClaims(
                    userId,
                    tenantId,
                    role,
                    permissions,
                    sessionId,
                    userAuthVersionNum == null ? 0L : userAuthVersionNum.longValue(),
                    tenantAuthVersionNum == null ? null : tenantAuthVersionNum.longValue()
            );
        } catch (JwtException | IllegalArgumentException ex) {
            throw AuthException.unauthorized("INVALID_TOKEN", "Phiên đăng nhập không hợp lệ hoặc đã hết hạn.");
        }
    }
}
