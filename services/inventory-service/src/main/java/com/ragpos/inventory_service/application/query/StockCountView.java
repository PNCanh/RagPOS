package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.adapter.out.persistence.entity.StockCountEntity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** A finished count (FR-INV04): S at the cutoff version, the counted quantity and their difference. */
public record StockCountView(
        UUID countId,
        UUID productId,
        UUID countSessionId,
        Instant countedAt,
        long cutoffVersion,
        BigDecimal systemQuantity,
        BigDecimal actualQuantity,
        BigDecimal deltaQuantity,
        UUID countedBy,
        String note,
        Instant createdAt,
        /** The adjustment request raised from this count, if any (one per count). */
        UUID adjustmentId
) {
    public static StockCountView of(StockCountEntity c, UUID adjustmentId) {
        return new StockCountView(c.getCountId(), c.getProductId(), c.getCountSessionId(), c.getCountedAt(), c.getCutoffVersion(),
                c.getSystemQuantity(), c.getActualQuantity(), c.getDeltaQuantity(), c.getCountedBy(), c.getNote(), c.getCreatedAt(),
                adjustmentId);
    }
}
