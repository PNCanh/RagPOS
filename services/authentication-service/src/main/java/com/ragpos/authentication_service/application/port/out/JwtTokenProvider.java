package com.ragpos.authentication_service.application.port.out;

import com.ragpos.authentication_service.domain.model.RoleCode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Issues and parses signed HS256 JWT access tokens.
 */
public interface JwtTokenProvider {

    IssuedAccessToken issueAccessToken(AccessTokenClaims claims, Instant issuedAt, Instant expiresAt);

    AccessTokenClaims parseAndValidate(String token);

    record AccessTokenClaims(
            UUID userId,
            UUID tenantId,
            RoleCode role,
            List<String> permissions,
            UUID sessionId,
            long userAuthVersion,
            Long tenantAuthVersion
    ) {
    }

    record IssuedAccessToken(String token, Instant expiresAt) {
    }
}
