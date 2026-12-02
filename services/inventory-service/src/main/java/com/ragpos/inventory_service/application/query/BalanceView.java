package com.ragpos.inventory_service.application.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Read model of one product's stock position. Names/SKUs come from Product Service, not stored here. */
public record BalanceView(
        UUID productId,
        String unitCode,
        int quantityScale,
        BigDecimal onHandQuantity,
        BigDecimal reservedQuantity,
        BigDecimal availableQuantity,
        BigDecimal minimumQuantity,
        boolean lowStock,
        long version,
        Instant updatedAt
) {
}
