package com.ragpos.order_service.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.UUID;

public record OrderLine(UUID productId, BigDecimal quantity, BigDecimal unitPrice) {

    public OrderLine {
        Objects.requireNonNull(productId, "productId");
        quantity = normalize(quantity, 3, "quantity");
        unitPrice = normalize(unitPrice, 2, "unitPrice");
        if (quantity.signum() <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
        if (unitPrice.signum() < 0) {
            throw new IllegalArgumentException("unitPrice must not be negative");
        }
    }

    public BigDecimal grossAmount() {
        return quantity.multiply(unitPrice);
    }

    private static BigDecimal normalize(BigDecimal value, int scale, String field) {
        Objects.requireNonNull(value, field);
        BigDecimal normalized;
        try {
            normalized = value.setScale(scale, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(field + " has too many decimal places", exception);
        }
        if (normalized.precision() > 18) {
            throw new IllegalArgumentException(field + " exceeds precision 18");
        }
        return normalized;
    }
}
