package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.domain.model.MovementType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record StockTransactionView(
        UUID transactionId,
        UUID productId,
        MovementType movementType,
        BigDecimal quantityDelta,
        BigDecimal onHandBefore,
        BigDecimal onHandAfter,
        BigDecimal reservedBefore,
        BigDecimal reservedAfter,
        UUID orderId,
        UUID orderItemId,
        UUID reservationId,
        UUID adjustmentId,
        UUID receiptItemId,
        UUID operationId,
        UUID actorUserId,
        String sourceService,
        String reason,
        Instant occurredAt
) {
}
