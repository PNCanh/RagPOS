package com.ragpos.order_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Inventory Service reservation contract (FR-INV08). The request key is the order id, so a retried
 * confirm receives the same reservation instead of holding stock twice. See docs/api-contracts.md.
 */
public interface InventoryPort {

    record ReservationLine(UUID orderItemId, UUID productId, BigDecimal quantity) {
    }

    record ReservationResult(UUID reservationId, Instant expiresAt) {
    }

    /** All-or-nothing hold; insufficient stock surfaces as a 409 DomainException with one fieldError per product. */
    ReservationResult reserve(UUID tenantId, UUID actorUserId, UUID orderId, List<ReservationLine> lines);

    /** Frees an ACTIVE hold; a hold that is already released or expired is treated as released. */
    void release(UUID tenantId, UUID actorUserId, UUID reservationId, String reason);
}
