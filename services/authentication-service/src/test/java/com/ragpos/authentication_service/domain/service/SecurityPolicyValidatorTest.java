package com.ragpos.authentication_service.domain.service;

import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityPolicyValidatorTest {

    @Test
    void validatesIntegerAndBooleanPolicyValues() {
        assertThat(SecurityPolicyValidator.validateAndNormalize(SecurityPolicyDefaults.ACCESS_TOKEN_TTL_MINUTES, 30))
                .isEqualTo(30);
        assertThat(SecurityPolicyValidator.validateAndNormalize(SecurityPolicyDefaults.PASSWORD_MIN_LENGTH, 72))
                .isEqualTo(72);
        assertThat(SecurityPolicyValidator.validateAndNormalize(SecurityPolicyDefaults.PASSWORD_HISTORY_SIZE, 0))
                .isEqualTo(0);
        assertThat(SecurityPolicyValidator.validateAndNormalize(SecurityPolicyDefaults.PASSWORD_REQUIRE_SPECIAL, false))
                .isEqualTo(false);
    }

    @Test
    void rejectsUnknownKeysWrongTypesAndOutOfBoundsValues() {
        assertThatThrownBy(() -> SecurityPolicyValidator.validateAndNormalize("auth.unknown_key", 10))
                .isInstanceOf(AuthException.class)
                .hasFieldOrPropertyWithValue("httpStatus", 400);

        assertThatThrownBy(() -> SecurityPolicyValidator.validateAndNormalize(SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS, "5"))
                .isInstanceOf(AuthException.class)
                .hasFieldOrPropertyWithValue("httpStatus", 400);

        assertThatThrownBy(() -> SecurityPolicyValidator.validateAndNormalize(SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS, 0))
                .isInstanceOf(AuthException.class)
                .hasFieldOrPropertyWithValue("httpStatus", 400);

        assertThatThrownBy(() -> SecurityPolicyValidator.validateAndNormalize(SecurityPolicyDefaults.ACCESS_TOKEN_TTL_MINUTES, 1441))
                .isInstanceOf(AuthException.class)
                .hasFieldOrPropertyWithValue("httpStatus", 400);

        assertThatThrownBy(() -> SecurityPolicyValidator.validateAndNormalize(SecurityPolicyDefaults.PASSWORD_MIN_LENGTH, 4))
                .isInstanceOf(AuthException.class)
                .hasFieldOrPropertyWithValue("httpStatus", 400);

        assertThatThrownBy(() -> SecurityPolicyValidator.validateAndNormalize(SecurityPolicyDefaults.PASSWORD_MIN_LENGTH, 73))
                .isInstanceOf(AuthException.class)
                .hasFieldOrPropertyWithValue("httpStatus", 400);

        assertThatThrownBy(() -> SecurityPolicyValidator.validateAndNormalize(SecurityPolicyDefaults.PASSWORD_REQUIRE_DIGIT, 1))
                .isInstanceOf(AuthException.class)
                .hasFieldOrPropertyWithValue("httpStatus", 400);
    }
}
