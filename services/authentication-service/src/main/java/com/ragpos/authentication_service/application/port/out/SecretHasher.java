package com.ragpos.authentication_service.application.port.out;

/**
 * Hashes and verifies slow-hash secrets (passwords and 6-digit Quick PINs).
 */
public interface SecretHasher {

    String hash(String rawSecret);

    boolean matches(String rawSecret, String encodedHash);
}
