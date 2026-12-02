package com.ragpos.inventory_service.adapter.in.web.dto;

import java.math.BigDecimal;

/** Null clears the threshold (no warning for that product). */
public record SetMinimumRequest(BigDecimal minimumQuantity) {
}
