package com.ragpos.order_service.adapter.out.persistence;

import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.order_service.application.command.CompleteCashOrder;
import com.ragpos.order_service.application.command.CompleteCashOrder.Checkout;
import com.ragpos.order_service.application.command.CompleteCashOrder.InvalidCash;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.CashPayment;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.NotFound;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.PaymentPending;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class CashCheckoutPersistence implements CompleteCashOrder.Store {

    private final JdbcClient jdbc;

    CashCheckoutPersistence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Optional<Checkout> prepare(UUID tenant, UUID actor, UUID order, String requestKey,
                                      BigDecimal cashReceived, String method, boolean canCollect) {
        Order current = lockOrder(tenant, order);
        if ("TRANSFER".equals(method)) {
            cashReceived = current.total(); // a transfer is exactly the order total; nothing to give back
        }
        if (!actor.equals(current.createdBy())) {
            throw new NotFound();
        }
        if (!"AWAITING_PAYMENT".equals(current.status()) && !"PAID_PENDING_STOCK".equals(current.status())
                && !"COMPLETED".equals(current.status())) {
            throw new Conflict("Order is not ready for cash checkout");
        }
        if (current.reservationId() == null) {
            throw new Conflict("Order has no stock reservation");
        }
        String hash = jdbc.sql("SELECT encode(sha256(convert_to(:key, 'UTF8')), 'hex')")
                .param("key", requestKey).query(String.class).single();
        boolean previouslyRefused = requestSql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests
                    WHERE tenant_id = :tenant AND operation_type = 'CASH_CHECKOUT'
                      AND request_key = :orderKey || ':' || :hash AND status = 'FAILED')
                """, tenant, order).param("hash", hash).query(Boolean.class).single();
        if (previouslyRefused) {
            throw new Conflict("Cash payment was refused");
        }
        Optional<Attempt> previous = requestSql("""
                SELECT operation_id, request_hash, status, (result_data ->> 'cash_received')::numeric AS cash_received,
                       coalesce(result_data ->> 'payment_method', 'CASH') AS payment_method
                FROM operation_requests
                WHERE tenant_id = :tenant AND operation_type = 'CASH_CHECKOUT' AND request_key = :orderKey
                """, tenant, order).query((row, index) -> new Attempt(row.getObject("operation_id", UUID.class),
                        row.getString("request_hash"), row.getString("status"), row.getBigDecimal("cash_received"),
                        row.getString("payment_method")))
                .optional();
        if (previous.isPresent()) {
            Attempt attempt = previous.get();
            if (hash.equals(attempt.hash()) && attempt.cashReceived() != null && cashReceived != null
                    && cashReceived.compareTo(attempt.cashReceived()) != 0) {
                throw new Conflict("Cash received differs from the original checkout");
            }
            if (hash.equals(attempt.hash()) && !method.equals(attempt.method())) {
                throw new Conflict("Payment method differs from the original checkout");
            }
            if (!"FAILED".equals(attempt.status())) {
                if (!hash.equals(attempt.hash())) {
                    throw new Conflict("A different cash checkout request already exists for this order");
                }
                if ("COMPLETED".equals(current.status())) {
                    return Optional.empty();
                }
                if ("AWAITING_PAYMENT".equals(current.status()) && attempt.cashReceived() == null) {
                    throw new Conflict("Previous cash checkout needs reconciliation");
                }
                return Optional.of(new Checkout(attempt.id(), current.reservationId(), current.total(),
                        current.currency(), attempt.cashReceived(), "PAID_PENDING_STOCK".equals(current.status()), false,
                        attempt.method()));
            }
            if (hash.equals(attempt.hash())) {
                throw new Conflict("Cash payment was refused");
            }
        }
        if (!"AWAITING_PAYMENT".equals(current.status()) || current.paymentId() != null) {
            throw new Conflict("Order has an existing payment");
        }
        // QR creation takes the same order lock. Check before opening a cash operation.
        if (requestSql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests
                    WHERE tenant_id = :tenant AND operation_type = 'QR_CHECKOUT'
                      AND (request_key = :orderKey OR request_key LIKE :orderKey || ':%')
                      AND status IN ('PROCESSING', 'NEEDS_RECONCILIATION'))
                """, tenant, order).query(Boolean.class).single()) {
            throw new PaymentPending();
        }
        if (cashReceived == null || cashReceived.compareTo(current.total()) < 0) {
            throw new InvalidCash("Cash received is required and must cover the order total");
        }
        if (current.total().signum() == 0 && cashReceived.signum() != 0) {
            throw new InvalidCash("A zero-total order must record zero cash received");
        }
        if (!canCollect) {
            throw new Unavailable("Payment and Inventory integrations are required for cash checkout");
        }
        if (previous.isPresent()) {
            // Keep the refused key replayable while freeing the per-order slot for a new attempt.
            requestSql("""
                    UPDATE operation_requests
                    SET request_key = :orderKey || ':' || request_hash, updated_at = CURRENT_TIMESTAMP
                    WHERE tenant_id = :tenant AND operation_type = 'CASH_CHECKOUT' AND request_key = :orderKey
                      AND status = 'FAILED'
                    """, tenant, order).update();
        }
        UUID operationId = UUID.randomUUID();
        requestSql("""
                INSERT INTO operation_requests (operation_id, tenant_id, operation_type, request_key,
                    request_hash, actor_user_id, status, result_data)
                VALUES (:operation, :tenant, 'CASH_CHECKOUT', :orderKey, :hash, :actor, 'PROCESSING',
                    jsonb_build_object('cash_received', CAST(:cashReceived AS numeric), 'payment_method', :method))
                """, tenant, order).param("operation", operationId).param("hash", hash).param("actor", actor)
                .param("cashReceived", cashReceived).param("method", method).update();
        return Optional.of(new Checkout(operationId, current.reservationId(), current.total(), current.currency(),
                cashReceived, false, true, method));
    }

    @Override
    @Transactional
    public Optional<Checkout> recover(UUID tenant, UUID actor, UUID order) {
        Order current = lockOrder(tenant, order);
        if (!actor.equals(current.createdBy())) {
            throw new NotFound();
        }
        boolean paid = current.paymentId() != null;
        boolean recoverable = paid
                ? "PAID_PENDING_STOCK".equals(current.status()) || "COMPLETED".equals(current.status())
                : "AWAITING_PAYMENT".equals(current.status());
        if (current.reservationId() == null || !recoverable) {
            throw new Conflict("Order is not ready for cash recovery");
        }
        UUID operation = requestSql("""
                SELECT operation_id FROM operation_requests
                WHERE tenant_id = :tenant AND operation_type = 'CASH_CHECKOUT' AND request_key = :orderKey
                  AND status = :status
                """, tenant, order).param("status", paid ? "SUCCEEDED" : "PROCESSING")
                .query(UUID.class).optional().orElseThrow(() -> new Conflict("No recoverable cash checkout"));
        if ("COMPLETED".equals(current.status())) {
            return Optional.empty();
        }
        return Optional.of(new Checkout(operation, current.reservationId(), current.total(),
                current.currency(), null, paid, false, null));
    }

    @Override
    @Transactional
    public void recordRefusal(UUID tenant, UUID order, UUID operationId) {
        lockOrder(tenant, order);
        updateAttempt(tenant, order, operationId, "FAILED");
    }

    @Override
    @Transactional
    public void recordPayment(UUID tenant, UUID actor, UUID order, UUID operationId, CashPayment payment) {
        Order current = lockOrder(tenant, order);
        if (payment.paymentId().equals(current.paymentId())
                && ("PAID_PENDING_STOCK".equals(current.status()) || "COMPLETED".equals(current.status()))) {
            return;
        }
        if (!"AWAITING_PAYMENT".equals(current.status()) || current.paymentId() != null
                || updateAttempt(tenant, order, operationId, "SUCCEEDED") != 1) {
            throw new Conflict("Cash payment needs reconciliation");
        }
        orderSql("""
                UPDATE orders SET status = 'PAID_PENDING_STOCK', payment_id = :payment, paid_at = :paidAt,
                    payment_method = coalesce((SELECT result_data ->> 'payment_method' FROM operation_requests
                        WHERE tenant_id = :tenant AND operation_id = :operation), 'CASH'),
                    updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND order_id = :order
                """, tenant, order).param("payment", payment.paymentId()).param("operation", operationId)
                .param("paidAt", payment.paidAt().atOffset(ZoneOffset.UTC)).update();
        history(tenant, actor, order, "CASH_PAYMENT_CONFIRMED", "AWAITING_PAYMENT", "PAID_PENDING_STOCK");
    }

    @Override
    @Transactional
    public void complete(UUID tenant, UUID actor, UUID order, UUID stockOperationId) {
        Order current = lockOrder(tenant, order);
        if ("COMPLETED".equals(current.status()) && stockOperationId.equals(current.stockOperationId())) {
            return;
        }
        if (!"PAID_PENDING_STOCK".equals(current.status()) || current.paymentId() == null) {
            throw new Conflict("Only a paid order awaiting stock can be completed");
        }
        orderSql("""
                UPDATE orders SET status = 'COMPLETED', stock_operation_id = :stockOperation,
                    completed_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND order_id = :order
                """, tenant, order).param("stockOperation", stockOperationId).update();
        history(tenant, actor, order, "COMPLETE_ORDER", "PAID_PENDING_STOCK", "COMPLETED");
        orderSql("""
                INSERT INTO outbox_events (tenant_id, event_type, schema_version, aggregate_type, aggregate_id,
                    payload, status)
                SELECT o.tenant_id, 'OrderCompleted', 1, 'Order', o.order_id,
                    jsonb_build_object('tenant_id', o.tenant_id, 'order_id', o.order_id,
                        'order_number', o.order_number, 'completed_at', o.completed_at,
                        'currency', o.currency, 'total_amount', o.total_amount,
                        'payment_id', o.payment_id, 'payment_method', o.payment_method,
                        'stock_operation_id', o.stock_operation_id,
                        'items', (SELECT jsonb_agg(jsonb_build_object(
                            'order_item_id', i.order_item_id, 'product_id', i.product_id, 'sku', i.sku_snapshot,
                            'product_name', i.product_name_snapshot, 'unit', i.unit_snapshot,
                            'quantity', i.quantity, 'unit_price', i.unit_price, 'line_total_amount', i.line_total_amount)
                            ORDER BY i.order_item_id)
                            FROM order_items i WHERE i.tenant_id = o.tenant_id AND i.order_id = o.order_id)),
                    'PENDING'
                FROM orders o WHERE o.tenant_id = :tenant AND o.order_id = :order
                """, tenant, order).update();
    }

    private int updateAttempt(UUID tenant, UUID order, UUID operationId, String status) {
        return requestSql("""
                UPDATE operation_requests SET status = :status, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND operation_type = 'CASH_CHECKOUT' AND request_key = :orderKey
                  AND operation_id = :operation AND status = 'PROCESSING'
                """, tenant, order).param("status", status).param("operation", operationId).update();
    }

    private Order lockOrder(UUID tenant, UUID order) {
        return orderSql("""
                SELECT status, created_by, reservation_id, payment_id, stock_operation_id, total_amount, currency
                FROM orders WHERE tenant_id = :tenant AND order_id = :order FOR UPDATE
                """, tenant, order)
                .query((row, index) -> new Order(row.getString("status"), row.getObject("created_by", UUID.class),
                        row.getObject("reservation_id", UUID.class), row.getObject("payment_id", UUID.class),
                        row.getObject("stock_operation_id", UUID.class), row.getBigDecimal("total_amount"),
                        row.getString("currency"))).optional().orElseThrow(NotFound::new);
    }

    private void history(UUID tenant, UUID actor, UUID order, String action, String oldStatus, String newStatus) {
        orderSql("""
                INSERT INTO order_history (history_id, tenant_id, order_id, action, old_status, new_status,
                    actor_user_id, occurred_at)
                VALUES (:id, :tenant, :order, :action, :old, :new, :actor, CURRENT_TIMESTAMP)
                """, tenant, order).param("id", UUID.randomUUID()).param("action", action)
                .param("old", oldStatus).param("new", newStatus).param("actor", actor).update();
    }

    private JdbcClient.StatementSpec requestSql(String sql, UUID tenant, UUID order) {
        return jdbc.sql(sql).param("tenant", tenant).param("orderKey", order.toString());
    }

    private JdbcClient.StatementSpec orderSql(String sql, UUID tenant, UUID order) {
        return jdbc.sql(sql).param("tenant", tenant).param("order", order);
    }

    private record Order(String status, UUID createdBy, UUID reservationId, UUID paymentId, UUID stockOperationId,
                         BigDecimal total, String currency) {
    }

    private record Attempt(UUID id, String hash, String status, BigDecimal cashReceived, String method) {
    }
}
