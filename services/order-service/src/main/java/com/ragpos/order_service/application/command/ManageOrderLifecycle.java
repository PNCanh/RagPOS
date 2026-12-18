package com.ragpos.order_service.application.command;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class ManageOrderLifecycle {

    private final Store store;
    private final ObjectProvider<Inventory> inventory;
    private final ObjectProvider<Payment> payment;

    public ManageOrderLifecycle(Store store, ObjectProvider<Inventory> inventory, ObjectProvider<Payment> payment) {
        this.store = store;
        this.inventory = inventory;
        this.payment = payment;
    }

    public void confirm(UUID tenantId, UUID actorId, UUID orderId) {
        // Check availability before recording a reservation attempt that would freeze editing.
        Inventory stock = inventory.getIfAvailable();
        Optional<ReservationAttempt> attempt = store.beginConfirmation(tenantId, actorId, orderId, stock != null);
        if (attempt.isEmpty()) {
            return;
        }
        ReservationAttempt request = attempt.get();
        Optional<UUID> reservation = stock.reserve(tenantId, orderId, request.operationId(), request.items());
        store.finishConfirmation(tenantId, actorId, orderId, request.operationId(), reservation.orElse(null));
        if (reservation.isEmpty()) {
            throw new Conflict("Insufficient stock");
        }
    }

    public void cancel(UUID tenantId, UUID actorId, UUID orderId, String reason) {
        if (reason == null || reason.isBlank() || reason.indexOf(0) >= 0) {
            throw new InvalidReason();
        }
        Optional<UUID> reservation = store.prepareCancellation(tenantId, actorId, orderId, reason);
        if (reservation.isEmpty()) {
            return;
        }

        Inventory stock = inventory.getIfAvailable();
        Payment payments = payment.getIfAvailable();
        if (stock == null || payments == null) {
            throw new Unavailable("Inventory and Payment are required to cancel a reserved order");
        }
        if (!payments.closeUnpaidOrder(tenantId, orderId, actorId)) {
            throw new Conflict("Payment has succeeded or its result is still uncertain");
        }
        stock.release(tenantId, orderId, reservation.get());
        store.finishCancellation(tenantId, actorId, orderId, reservation.get(), reason);
    }

    public interface Inventory {
        // Repeating an operation returns the same outcome. Empty means a definitive refusal with no stock held.
        Optional<UUID> reserve(UUID tenantId, UUID orderId, UUID operationId, List<StockItem> items);

        // Repeating a release for this reservation is safe. Return only after release is confirmed.
        void release(UUID tenantId, UUID orderId, UUID reservationId);

        // Return the confirmed stock operation. A retry of the same operation must return the same reference.
        UUID issue(UUID tenantId, UUID orderId, UUID reservationId, UUID operationId);
    }

    public interface Payment {
        // Empty only for a recorded refusal. Unknown and pending results must throw.
        Optional<CashPayment> lookupCash(UUID tenantId, UUID orderId, UUID operationId);

        // True means the order is unpaid and further payment attempts for it have been durably blocked.
        boolean closeUnpaidOrder(UUID tenantId, UUID orderId, UUID actorId);

        VerifyAndCloseUnpaid.Result verifyAndCloseUnpaid(UUID tenantId, UUID orderId);

        // Serialize new collections with closeUnpaidOrder. Verify the reservation before collecting.
        // Replay a recorded outcome even after the reservation expires. Empty means definitely not collected.
        Optional<CashPayment> collectCash(UUID tenantId, UUID orderId, UUID actorId, UUID reservationId,
                                          UUID operationId, BigDecimal amount, String currency, BigDecimal cashReceived);
    }

    public record CashPayment(UUID paymentId, Instant paidAt) {
        public CashPayment {
            java.util.Objects.requireNonNull(paymentId, "paymentId");
            java.util.Objects.requireNonNull(paidAt, "paidAt");
        }
    }

    public interface Store {
        Optional<ReservationAttempt> beginConfirmation(UUID tenantId, UUID actorId, UUID orderId,
                                                       boolean inventoryAvailable);
        void finishConfirmation(UUID tenantId, UUID actorId, UUID orderId, UUID operationId, UUID reservationId);
        Optional<UUID> prepareCancellation(UUID tenantId, UUID actorId, UUID orderId, String reason);
        void finishCancellation(UUID tenantId, UUID actorId, UUID orderId, UUID reservationId, String reason);
    }

    public record StockItem(UUID productId, BigDecimal quantity) {
    }

    public record ReservationAttempt(UUID operationId, List<StockItem> items) {
    }

    public static class NotFound extends RuntimeException {
    }

    public static class Conflict extends RuntimeException {
        public Conflict(String message) {
            super(message);
        }
    }

    public static class PaymentPending extends Conflict {
        public PaymentPending() {
            super("PAYMENT_PENDING");
        }
    }

    public static class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }

    public static class InvalidReason extends RuntimeException {
    }
}
