package com.ragpos.order_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Payment Service lookups used to decide whether a confirmed order may be reopened or its hold released. */
public interface PaymentPort {

    record PaymentSnapshot(UUID paymentId, String status, String method, BigDecimal amount, Instant paidAt) {
        /** Money was collected (SUCCEEDED, or later refunded in part or full). */
        public boolean isCollected() {
            return "SUCCEEDED".equals(status) || "REFUND_PENDING".equals(status) || "REFUNDED".equals(status);
        }
    }

    Optional<PaymentSnapshot> find(UUID tenantId, UUID actorUserId, UUID paymentId);

    Optional<PaymentSnapshot> latestForOrder(UUID tenantId, UUID actorUserId, UUID orderId);
}
