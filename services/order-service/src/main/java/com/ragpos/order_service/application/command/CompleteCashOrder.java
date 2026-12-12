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

    public void execute(UUID tenantId, UUID actorId, UUID orderId, String requestKey) {
        if (requestKey == null || requestKey.isBlank() || requestKey.length() > 128 || requestKey.indexOf(0) >= 0) {
            throw new InvalidKey();
        }
        Inventory stock = inventory.getIfAvailable();
        Payment payments = payment.getIfAvailable();
        Optional<Checkout> pending = store.prepare(
                tenantId, actorId, orderId, requestKey, payments != null && stock != null);
        if (pending.isEmpty()) {
            return;
        }
        Checkout order = pending.get();
        if (!order.paid()) {
            if (payments == null) {
                throw new Unavailable("Payment integration is unavailable");
            }
            Optional<CashPayment> collected = payments.collectCash(tenantId, orderId, order.reservationId(),
                    order.operationId(), order.total(), order.currency());
            if (collected.isEmpty()) {
                store.recordRefusal(tenantId, orderId, order.operationId());
                throw new Conflict("Cash payment was refused");
            }
            store.recordPayment(tenantId, actorId, orderId, order.operationId(), collected.get());
        }
        if (stock == null) {
            throw new Unavailable("Inventory integration is unavailable");
        }
        UUID stockOperation = stock.issue(tenantId, orderId, order.reservationId(), order.operationId());
        if (stockOperation == null) {
            throw new Unavailable("Stock issue could not be confirmed");
        }
        store.complete(tenantId, actorId, orderId, stockOperation);
    }

    public interface Store {
        Optional<Checkout> prepare(UUID tenantId, UUID actorId, UUID orderId, String requestKey, boolean canCollect);
        void recordRefusal(UUID tenantId, UUID orderId, UUID operationId);
        void recordPayment(UUID tenantId, UUID actorId, UUID orderId, UUID operationId, CashPayment payment);
        void complete(UUID tenantId, UUID actorId, UUID orderId, UUID stockOperationId);
    }

    public record Checkout(UUID operationId, UUID reservationId, BigDecimal total, String currency, boolean paid) {
    }

    public static class InvalidKey extends RuntimeException {
    }
}
