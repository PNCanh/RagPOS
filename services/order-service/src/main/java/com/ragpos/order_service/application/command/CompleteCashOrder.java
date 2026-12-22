package com.ragpos.order_service.application.command;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.order_service.application.command.ManageOrderLifecycle.CashPayment;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Inventory;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Payment;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class CompleteCashOrder {

    private final Store store;
    private final ObjectProvider<Inventory> inventory;
    private final ObjectProvider<Payment> payment;

    public CompleteCashOrder(Store store, ObjectProvider<Inventory> inventory, ObjectProvider<Payment> payment) {
        this.store = store;
        this.inventory = inventory;
        this.payment = payment;
    }

    public void execute(UUID tenantId, UUID actorId, UUID orderId, String requestKey, BigDecimal cashReceived,
                        String method) {
        if (requestKey == null || requestKey.isBlank() || requestKey.length() > 128 || requestKey.indexOf(0) >= 0) {
            throw new InvalidKey();
        }
        String paymentMethod = method == null || method.isBlank() ? "CASH" : method.trim().toUpperCase();
        if (!paymentMethod.equals("CASH") && !paymentMethod.equals("TRANSFER")) {
            throw new InvalidCash("Payment method must be CASH or TRANSFER");
        }
        if (cashReceived != null && (cashReceived.signum() < 0
                || (cashReceived.signum() != 0 && ((long) cashReceived.precision() - cashReceived.scale() > 16
                || cashReceived.stripTrailingZeros().scale() > 2)))) {
            throw new InvalidCash("Invalid cashReceived amount");
        }
        Inventory stock = inventory.getIfAvailable();
        Payment payments = payment.getIfAvailable();
        Optional<Checkout> pending = store.prepare(
                tenantId, actorId, orderId, requestKey, cashReceived == null ? null : cashReceived.setScale(2),
                paymentMethod, payments != null && stock != null);
        pending.ifPresent(order -> finish(tenantId, actorId, orderId, order, false));
    }

    public void recover(UUID tenantId, UUID actorId, UUID orderId) {
        store.recover(tenantId, actorId, orderId)
                .ifPresent(order -> finish(tenantId, actorId, orderId, order, true));
    }

    private void finish(UUID tenantId, UUID actorId, UUID orderId, Checkout order, boolean lookupOnly) {
        Inventory stock = inventory.getIfAvailable();
        if (stock == null) {
            throw new Unavailable("Inventory integration is unavailable");
        }
        if (!order.paid()) {
            Payment payments = payment.getIfAvailable();
            if (payments == null) {
                throw new Unavailable("Payment integration is unavailable");
            }
            Optional<CashPayment> collected;
            if (lookupOnly) {
                collected = payments.lookupCash(tenantId, orderId, order.operationId());
            } else {
                if (order.fresh()) {
                    try {
                        stock.requirePayable(tenantId, orderId, order.reservationId());
                    } catch (Conflict refused) {
                        store.recordRefusal(tenantId, orderId, order.operationId());
                        throw refused;
                    }
                }
                try {
                    collected = payments.collectCash(tenantId, orderId, actorId, order.reservationId(),
                            order.operationId(), order.total(), order.currency(), order.cashReceived(), order.method());
                } catch (ManageOrderLifecycle.PaymentPending pending) {
                    store.recordRefusal(tenantId, orderId, order.operationId());
                    throw pending;
                }
            }
            if (collected.isEmpty()) {
                store.recordRefusal(tenantId, orderId, order.operationId());
                throw new Conflict("Cash payment was refused");
            }
            store.recordPayment(tenantId, actorId, orderId, order.operationId(), collected.get());
        }
        UUID stockOperation = stock.issue(tenantId, orderId, order.reservationId(), order.operationId());
        if (stockOperation == null) {
            throw new Unavailable("Stock issue could not be confirmed");
        }
        store.complete(tenantId, actorId, orderId, stockOperation);
    }

    public interface Store {
        Optional<Checkout> recover(UUID tenantId, UUID actorId, UUID orderId);
        Optional<Checkout> prepare(UUID tenantId, UUID actorId, UUID orderId, String requestKey,
                                   BigDecimal cashReceived, String method, boolean canCollect);
        void recordRefusal(UUID tenantId, UUID orderId, UUID operationId);
        void recordPayment(UUID tenantId, UUID actorId, UUID orderId, UUID operationId, CashPayment payment);
        void complete(UUID tenantId, UUID actorId, UUID orderId, UUID stockOperationId);
    }

    /** {@code method} CASH or TRANSFER; null only on recovery, which never collects again. */
    public record Checkout(UUID operationId, UUID reservationId, BigDecimal total, String currency,
                           BigDecimal cashReceived, boolean paid, boolean fresh, String method) {
    }

    public static class InvalidKey extends RuntimeException {
    }

    public static class InvalidCash extends RuntimeException {
        public InvalidCash(String message) {
            super(message);
        }
    }
}
