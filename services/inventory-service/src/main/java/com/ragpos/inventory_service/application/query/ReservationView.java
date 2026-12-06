package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.adapter.out.persistence.entity.StockReservationEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockReservationItemEntity;
import com.ragpos.inventory_service.domain.model.ReservationStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Public shape of a hold; also the stored idempotent result of a reserve call. */
public record ReservationView(
        UUID reservationId,
        UUID orderId,
        ReservationStatus status,
        boolean requiresReconciliation,
        Instant expiresAt,
        Instant committedAt,
        Instant releasedAt,
        String releaseReason,
        Instant createdAt,
        List<Line> lines
) {
    public record Line(UUID orderItemId, UUID productId, BigDecimal quantity) {
    }

    public static ReservationView of(StockReservationEntity r, List<StockReservationItemEntity> items) {
        return new ReservationView(r.getReservationId(), r.getOrderId(), r.getStatus(), r.isRequiresReconciliation(),
                r.getExpiresAt(), r.getCommittedAt(), r.getReleasedAt(), r.getReleaseReason(), r.getCreatedAt(),
                items.stream().map(i -> new Line(i.getOrderItemId(), i.getProductId(), i.getQuantity())).toList());
    }
}
