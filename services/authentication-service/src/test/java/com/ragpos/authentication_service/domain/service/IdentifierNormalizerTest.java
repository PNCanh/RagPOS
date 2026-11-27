package com.ragpos.authentication_service.domain.service;

import com.ragpos.authentication_service.domain.model.AuthException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdentifierNormalizerTest {

    @Test
    void normalizesValidEmailAndPhoneAndTaxCode() {
        assertThat(IdentifierNormalizer.requireValidEmail("  ChuHo@RagPOS.VN "))
                .isEqualTo("chuho@ragpos.vn");
        assertThat(IdentifierNormalizer.requireValidPhone(" 090 123-4567 "))
                .isEqualTo("0901234567");
        assertThat(IdentifierNormalizer.requireValidTaxCode(" 0123456789-001 "))
                .isEqualTo("0123456789-001");
    }

    @Test
    void rejectsInvalidIdentifiers() {
        assertThatThrownBy(() -> IdentifierNormalizer.requireValidEmail("not-an-email"))
                .isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> IdentifierNormalizer.requireValidPhone("123"))
                .isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> IdentifierNormalizer.requireValidTaxCode("ABC123"))
                .isInstanceOf(AuthException.class);

        String over254Email = "a".repeat(245) + "@ragpos.vn";
        assertThat(over254Email.length()).isGreaterThan(254);
        assertThatThrownBy(() -> IdentifierNormalizer.requireValidEmail(over254Email))
                .isInstanceOf(AuthException.class);
    }
}
