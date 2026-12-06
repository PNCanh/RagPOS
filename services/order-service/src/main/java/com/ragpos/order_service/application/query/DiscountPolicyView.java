package com.ragpos.order_service.application.query;

import java.math.BigDecimal;
import java.time.Instant;

/** {@code configured} is false when the owner has not set a policy yet (no discount allowed). */
public record DiscountPolicyView(boolean configured, BigDecimal maxPercent, BigDecimal maxAmount, Instant updatedAt) {
}
