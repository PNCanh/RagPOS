package com.ragpos.authentication_service.application.port.out;

/**
 * Computes deterministic hashes for high-entropy tokens and one-time recovery codes.
 */
public interface TokenHasher {

    String hash(String rawToken);
}
