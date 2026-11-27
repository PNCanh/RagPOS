package com.ragpos.authentication_service.adapter.out.security;

import com.ragpos.authentication_service.application.port.out.SecretHasher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class BCryptSecretHasher implements SecretHasher {

    private final PasswordEncoder passwordEncoder;

    public BCryptSecretHasher(PasswordEncoder passwordEncoder) {
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public String hash(String rawSecret) {
        return passwordEncoder.encode(rawSecret);
    }

    @Override
    public boolean matches(String rawSecret, String encodedHash) {
        if (rawSecret == null || encodedHash == null) {
            return false;
        }
        return passwordEncoder.matches(rawSecret, encodedHash);
    }
}
