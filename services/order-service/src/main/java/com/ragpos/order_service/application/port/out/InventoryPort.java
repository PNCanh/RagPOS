package com.ragpos.order_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Inventory Service reservation contract (FR-INV08/09). Reserve and commit are keyed by the order id, so a retry
 * receives the same hold or the same deduction instead of a second one. See docs/api-contracts.md.
 */
public interface InventoryPort {

    record ReservationLine(UUID orderItemId, UUID productId, BigDecimal quantity) {
    }

    record ReservationResult(UUID reservationId, Instant expiresAt) {
    }

    record ReservationSnapshot(UUID reservationId, String status, Instant expiresAt) {
        public boolean isActive() {
            return "ACTIVE".equals(status);
        }
    }

    /** {@code stockOperationId} is the operation_requests id of the SALE_OUT; it completes the order. */
    record CommitOutcome(UUID stockOperationId) {
    }

    /** All-or-nothing hold; insufficient stock surfaces as a 409 DomainException with one fieldError per product. */
    ReservationResult reserve(UUID tenantId, UUID actorUserId, UUID orderId, List<ReservationLine> lines);

    Optional<ReservationSnapshot> find(UUID tenantId, UUID actorUserId, UUID reservationId);

    /** Frees an ACTIVE hold; a hold that is already released or expired is treated as released. */
    void release(UUID tenantId, UUID actorUserId, UUID reservationId, String reason);

    /** Turns the hold into SALE_OUT; a hold that lapsed answers 409 RESERVATION_NOT_ACTIVE, an outage 503. */
    CommitOutcome commit(UUID tenantId, UUID actorUserId, UUID reservationId, UUID orderId);
}
