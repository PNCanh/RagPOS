package com.ragpos.payment_service.application.command;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class CashPayment {

    private final Store store;
    private final ObjectProvider<Inventory> inventory;

    public CashPayment(Store store, ObjectProvider<Inventory> inventory) {
        this.store = store;
        this.inventory = inventory;
    }

    public Result collect(Request request) {
        Inventory stock = inventory.getIfAvailable();
        Result current = store.begin(request, stock != null);
        if (current.outcome() != Outcome.CHECK_RESERVATION) {
            return current;
        }
        // The Inventory port must replay the decision for this operation ID.
        boolean guaranteed = stock.guarantee(request.tenantId(), request.orderId(), request.reservationId(),
                request.operationId());
        return store.finish(request, guaranteed);
    }

    public Result lookup(UUID tenantId, UUID orderId, UUID operationId) {
        return store.lookup(tenantId, orderId, operationId);
    }

    public boolean closeUnpaid(UUID tenantId, UUID orderId, UUID actorId) {
        return store.closeUnpaid(tenantId, orderId, actorId);
    }

    public CloseResult verifyAndCloseUnpaid(UUID tenantId, UUID orderId) {
        return store.verifyAndCloseUnpaid(tenantId, orderId);
    }

    public enum CloseOutcome { PAID, CLOSED_UNPAID, UNKNOWN }

    public record CloseResult(CloseOutcome outcome, UUID paymentId, Instant paidAt) {
    }

    public interface Inventory {
        // False is a definitive refusal. Failures with an unknown outcome must throw.
        boolean guarantee(UUID tenantId, UUID orderId, UUID reservationId, UUID operationId);
    }

    public interface Store {
        Result lookup(UUID tenantId, UUID orderId, UUID operationId);
        Result begin(Request request, boolean inventoryAvailable);
        Result finish(Request request, boolean guaranteed);
        boolean closeUnpaid(UUID tenantId, UUID orderId, UUID actorId);
        CloseResult verifyAndCloseUnpaid(UUID tenantId, UUID orderId);
    }

    /** {@code method} CASH (cash in the drawer) or TRANSFER (bank transfer the cashier saw arrive); null means CASH. */
    public record Request(UUID tenantId, UUID actorId, UUID orderId, UUID reservationId, UUID operationId,
                          BigDecimal amount, String currency, BigDecimal cashReceived, String method) {
        public Request(UUID tenantId, UUID actorId, UUID orderId, UUID reservationId, UUID operationId,
                       BigDecimal amount, String currency, BigDecimal cashReceived) {
            this(tenantId, actorId, orderId, reservationId, operationId, amount, currency, cashReceived, null);
        }

        public Request {
            Objects.requireNonNull(tenantId, "tenantId");
            Objects.requireNonNull(actorId, "actorId");
            Objects.requireNonNull(orderId, "orderId");
            Objects.requireNonNull(reservationId, "reservationId");
            Objects.requireNonNull(operationId, "operationId");
            amount = money(amount);
            cashReceived = money(cashReceived);
            if (cashReceived.compareTo(amount) < 0 || (amount.signum() == 0 && cashReceived.signum() != 0)
                    || currency == null || !currency.matches("[A-Z]{3}")) {
                throw new IllegalArgumentException("Invalid received cash or currency");
            }
            method = method == null ? "CASH" : method;
            if (!method.equals("CASH") && !method.equals("TRANSFER")) {
                throw new IllegalArgumentException("Payment method must be CASH or TRANSFER");
            }
            if (method.equals("TRANSFER") && cashReceived.compareTo(amount) != 0) {
                throw new IllegalArgumentException("A transfer must equal the order total");
            }
        }

        private static BigDecimal money(BigDecimal value) {
            if (value == null || value.signum() < 0
                    || (value.signum() != 0 && ((long) value.precision() - value.scale() > 16
                    || value.stripTrailingZeros().scale() > 2))) {
                throw new IllegalArgumentException("Invalid money amount");
            }
            return value.setScale(2);
        }

        /** CASH keeps the original fingerprint so requests recorded before TRANSFER existed still replay. */
        public String fingerprintInput() {
            String base = String.join("|", actorId.toString(), orderId.toString(), reservationId.toString(),
                    amount.toPlainString(), currency, cashReceived.toPlainString());
            return method.equals("CASH") ? base : base + "|" + method;
        }
    }

    public enum Outcome {
        CHECK_RESERVATION, PAID, CASH_REFUSED, OPERATION_MISMATCH, ALREADY_PAID, PAYMENT_PENDING, UNKNOWN, UNAVAILABLE
    }

    public record Result(Outcome outcome, UUID paymentId, Instant paidAt) {
        public Result(Outcome outcome) {
            this(outcome, null, null);
        }
    }
}
