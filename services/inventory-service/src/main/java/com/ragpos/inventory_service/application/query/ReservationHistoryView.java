package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.domain.model.ReservationAction;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ReservationHistoryView(
        UUID historyId,
        UUID reservationId,
        UUID productId,
        ReservationAction action,
        BigDecimal quantityDelta,
        BigDecimal reservedBefore,
        BigDecimal reservedAfter,
        UUID actorUserId,
        String sourceService,
        String reason,
        Instant occurredAt
) {
}
