package com.ragpos.order_service.domain.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class OrderLineTests {

    private static final UUID PRODUCT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void calculatesGrossAmountForWholeUnits() {
        assertEquals(new BigDecimal("37500.00000"), line("3", "12500").grossAmount());
        assertEquals(new BigDecimal("39800.00000"), line("2", "19900").grossAmount());
    }

    @Test
    void keepsFractionalGrossAmountExactBeforeRoundingPolicyIsApplied() {
        assertEquals(new BigDecimal("0.25375"), line("0.125", "2.03").grossAmount());
    }

    @Test
    void acceptsZeroPrice() {
        assertEquals(new BigDecimal("0.00000"), line("1", "0").grossAmount());
    }

    @Test
    void rejectsInvalidQuantities() {
        assertThrows(IllegalArgumentException.class, () -> line("0", "12500"));
        assertThrows(IllegalArgumentException.class, () -> line("-1", "12500"));
        assertThrows(IllegalArgumentException.class, () -> line("0.0001", "12500"));
        assertThrows(IllegalArgumentException.class, () -> line("1000000000000000", "1"));
        assertThrows(IllegalArgumentException.class, () -> line("1e1000000", "1"));
        assertThrows(IllegalArgumentException.class, () -> line("1e-1000000", "1"));
    }

    @Test
    void rejectsInvalidPrices() {
        assertThrows(IllegalArgumentException.class, () -> line("1", "-1"));
        assertThrows(IllegalArgumentException.class, () -> line("1", "0.001"));
        assertThrows(IllegalArgumentException.class, () -> line("1", "10000000000000000"));
    }

    private static OrderLine line(String quantity, String unitPrice) {
        return new OrderLine(PRODUCT_ID, new BigDecimal(quantity), new BigDecimal(unitPrice));
    }
}
