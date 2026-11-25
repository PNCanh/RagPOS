package com.ragpos.authentication_service.application.port.out;

/**
 * Generates cryptographically strong opaque tokens (e.g. refresh tokens).
 */
public interface RefreshTokenGenerator {

    String generateToken();
}
