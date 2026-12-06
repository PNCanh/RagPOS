package com.ragpos.order_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Payment Service: start a collection for an order and read its outcome. */
public interface PaymentPort {

    /** Mirror of Payment's PaymentView; also the payment part of the checkout API answer. */
    record PaymentSnapshot(UUID paymentId, UUID orderId, String method, String status, BigDecimal amount, String currency,
                           BigDecimal cashReceived, BigDecimal cashChange, String providerName, String qrPayload,
                           Instant expiresAt, Instant paidAt, Instant createdAt) {

        public PaymentSnapshot(UUID paymentId, String status, String method, BigDecimal amount, Instant paidAt) {
            this(paymentId, null, method, status, amount, "VND", null, null, null, null, null, paidAt, null);
        }

        /** Money was collected (SUCCEEDED, or later refunded in part or full). */
        public boolean isCollected() {
            return "SUCCEEDED".equals(status) || "REFUND_PENDING".equals(status) || "REFUNDED".equals(status);
        }
    }

    record PaymentRequest(UUID orderId, String method, BigDecimal amount, String currency, BigDecimal cashReceived) {
    }

    Optional<PaymentSnapshot> find(UUID tenantId, UUID actorUserId, UUID paymentId);

    Optional<PaymentSnapshot> latestForOrder(UUID tenantId, UUID actorUserId, UUID orderId);

    /**
     * CASH settles at once; QR returns PENDING with the payload to render. Payment's own rules surface as
     * DomainExceptions with its codes (PAYMENT_ALREADY_COLLECTED, CASH_INSUFFICIENT); unreachable → 503.
     */
    PaymentSnapshot create(UUID tenantId, UUID actorUserId, PaymentRequest request, String idempotencyKey);

    /** Closes a pending QR session; a session that already ended is left alone. */
    void expire(UUID tenantId, UUID actorUserId, UUID paymentId);
}
