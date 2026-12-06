package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.adapter.out.persistence.entity.StockAdjustmentRequestEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockCountEntity;
import com.ragpos.inventory_service.domain.model.AdjustmentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** An adjustment request (FR-INV05) together with the count it was raised from. */
public record StockAdjustmentView(
        UUID adjustmentId,
        UUID productId,
        UUID countId,
        AdjustmentStatus status,
        /** Immutable delta of the count: what approval adds to the S current at that moment. */
        BigDecimal deltaQuantity,
        BigDecimal systemQuantity,
        BigDecimal actualQuantity,
        String reason,
        UUID requestedBy,
        UUID decidedBy,
        Instant decidedAt,
        String decisionReason,
        UUID supersedesId,
        Instant createdAt
) {
    public static StockAdjustmentView of(StockAdjustmentRequestEntity a, StockCountEntity count) {
        return new StockAdjustmentView(a.getAdjustmentId(), a.getProductId(), a.getCountId(), a.getStatus(),
                count.getDeltaQuantity(), count.getSystemQuantity(), count.getActualQuantity(), a.getReason(),
                a.getRequestedBy(), a.getDecidedBy(), a.getDecidedAt(), a.getDecisionReason(), a.getSupersedesId(), a.getCreatedAt());
    }
}
