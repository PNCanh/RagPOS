package com.ragpos.authentication_service.domain.service;

import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyValidatorTest {

    private final SecurityPolicySet defaultPolicy = SecurityPolicyDefaults.defaultPolicySet();

    @Test
    void acceptsCompliantPasswordAndSixDigitPin() {
        assertThatNoException().isThrownBy(() -> PasswordPolicyValidator.requireValidPassword("RagPos@2026", defaultPolicy));
        assertThatNoException().isThrownBy(() -> PasswordPolicyValidator.requireValidPin("123456"));
    }

    @Test
    void rejectsWeakPasswordAndNonSixDigitPin() {
        assertThat(PasswordPolicyValidator.validatePassword("weak", defaultPolicy)).hasSize(4);
        assertThatThrownBy(() -> PasswordPolicyValidator.requireValidPassword("lowercase1!", defaultPolicy))
                .isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> PasswordPolicyValidator.requireValidPin("12345"))
                .isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> PasswordPolicyValidator.requireValidPin("12ab56"))
                .isInstanceOf(AuthException.class);
    }

    @Test
    void rejectsPasswordsExceeding72Utf8Bytes() {
        String asciiOver72 = "RagPos@1" + "a".repeat(65);
        assertThatThrownBy(() -> PasswordPolicyValidator.requireValidPassword(asciiOver72, defaultPolicy))
                .isInstanceOf(AuthException.class);

        String multibyteOver72 = "RagPos@1" + "á".repeat(33);
        assertThatThrownBy(() -> PasswordPolicyValidator.requireValidPassword(multibyteOver72, defaultPolicy))
                .isInstanceOf(AuthException.class);
    }
}
