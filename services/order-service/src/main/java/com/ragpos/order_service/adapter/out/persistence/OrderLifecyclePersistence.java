package com.ragpos.order_service.adapter.out.persistence;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.ApplyReservationExpired;
import com.ragpos.order_service.application.command.ManageOrderLifecycle;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Closure;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.NotFound;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.PriceChange;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.ReservationAttempt;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.StockItem;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class OrderLifecyclePersistence implements ManageOrderLifecycle.Store, ApplyReservationExpired {

    private final JdbcClient jdbc;

    OrderLifecyclePersistence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void receive(Event event) {
        String hash = jdbc.sql("SELECT encode(sha256(convert_to(:payload, 'UTF8')), 'hex')")
                .param("payload", event.orderId() + ":" + event.reservationId() + ":" + event.expiredAt())
                .query(String.class).single();
        int inserted = jdbc.sql("""
                INSERT INTO operation_requests (tenant_id, operation_type, request_key, request_hash, source_service, status)
                VALUES (:tenant, 'RESERVATION_EXPIRED', :key, :hash, 'inventory-service', 'PROCESSING')
                ON CONFLICT (tenant_id, operation_type, request_key) DO NOTHING
                """).param("tenant", event.tenantId()).param("key", event.eventId().toString())
                .param("hash", hash).update();
        if (inserted == 0) {
            String previousHash = jdbc.sql("""
                    SELECT request_hash FROM operation_requests
                    WHERE tenant_id = :tenant AND operation_type = 'RESERVATION_EXPIRED' AND request_key = :key
                    """).param("tenant", event.tenantId()).param("key", event.eventId().toString())
                    .query(String.class).single();
            if (!hash.equals(previousHash)) {
                throw DomainException.conflict("IDEMPOTENCY_CONFLICT", "Event ID belongs to a different payload.");
            }
            return;
        }

        String outcome = applyExpiry(event);
        jdbc.sql("""
                UPDATE operation_requests SET status = :status, updated_at = CURRENT_TIMESTAMP,
                    result_data = jsonb_build_object('outcome', CAST(:outcome AS text),
                        'orderId', CAST(:order AS uuid), 'reservationId', CAST(:reservation AS uuid),
                        'expiredAt', CAST(:expiredAt AS timestamptz), 'reasonCode', 'EXPIRED')
                WHERE tenant_id = :tenant AND operation_type = 'RESERVATION_EXPIRED' AND request_key = :key
                """).param("tenant", event.tenantId()).param("key", event.eventId().toString())
                .param("status", "NEEDS_RECONCILIATION".equals(outcome) ? "NEEDS_RECONCILIATION" : "SUCCEEDED")
                .param("outcome", outcome).param("order", event.orderId()).param("reservation", event.reservationId())
                .param("expiredAt", event.expiredAt().atOffset(ZoneOffset.UTC)).update();
    }

    private String applyExpiry(Event event) {
        Order order = lockOrder(event.tenantId(), event.orderId());
        if (!event.reservationId().equals(order.reservationId())) {
            return "IGNORED_STALE";
        }
        if (order.hasPayment()) {
            return "NEEDS_RECONCILIATION";
        }
        if (!"AWAITING_PAYMENT".equals(order.status())) {
            return "IGNORED_STATE";
        }
        var expiredAt = event.expiredAt().atOffset(ZoneOffset.UTC);
        orderSql("""
                UPDATE orders SET status = 'CANCELLED', cancellation_reason = 'RESERVATION_EXPIRED',
                    cancelled_at = :expiredAt, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND order_id = :order
                """, event.tenantId(), event.orderId()).param("expiredAt", expiredAt).update();
        orderSql("""
                INSERT INTO order_history (history_id, tenant_id, order_id, action, old_status, new_status,
                    source_service, details, occurred_at)
                VALUES (:id, :tenant, :order, 'RESERVATION_EXPIRED', 'AWAITING_PAYMENT', 'CANCELLED',
                    'inventory-service', jsonb_build_object('eventId', CAST(:eventId AS uuid),
                        'reservationId', CAST(:reservation AS uuid)), :expiredAt)
                """, event.tenantId(), event.orderId()).param("id", UUID.randomUUID())
                .param("eventId", event.eventId()).param("reservation", event.reservationId())
                .param("expiredAt", expiredAt).update();
        return "APPLIED";
    }

    @Override
    @Transactional
    public Optional<ReservationAttempt> beginConfirmation(UUID tenantId, UUID actorId, UUID orderId,
                                                          boolean inventoryAvailable) {
        Order order = lockOrder(tenantId, orderId);
        requireCreator(order, actorId);
        if ("AWAITING_PAYMENT".equals(order.status()) && order.reservationId() != null) {
            return Optional.empty();
        }
        if (!"DRAFT".equals(order.status())) {
            throw new Conflict("Only a draft order can be confirmed");
        }
        List<StockItem> items = orderSql("""
                SELECT order_item_id, product_id, quantity, unit_snapshot, quantity_scale_snapshot, unit_price,
                    product_version_snapshot
                FROM order_items
                WHERE tenant_id = :tenant AND order_id = :order ORDER BY product_id
                """, tenantId, orderId).query((row, index) -> new StockItem(
                        row.getObject("order_item_id", UUID.class), row.getObject("product_id", UUID.class),
                        row.getBigDecimal("quantity"), row.getString("unit_snapshot"),
                        row.getInt("quantity_scale_snapshot"), row.getBigDecimal("unit_price"),
                        row.getObject("product_version_snapshot", Long.class))).list();
        if (items.isEmpty()) {
            throw new Conflict("An order must have at least one item");
        }
        boolean totalsMatch = orderSql("""
                SELECT COALESCE(SUM(i.gross_line_amount), 0) = o.gross_amount
                   AND COALESCE(SUM(i.line_discount_amount), 0) = o.discount_amount
                FROM orders o JOIN order_items i ON i.tenant_id = o.tenant_id AND i.order_id = o.order_id
                WHERE o.tenant_id = :tenant AND o.order_id = :order
                GROUP BY o.gross_amount, o.discount_amount
                """, tenantId, orderId).query(Boolean.class).single();
        if (!totalsMatch) {
            throw new Conflict("Order totals do not match the saved items");
        }
        if (!inventoryAvailable) {
            throw new Unavailable("Inventory integration is unavailable");
        }

        Optional<Attempt> previous = attempt(tenantId, orderId);
        if (previous.isPresent() && "PROCESSING".equals(previous.get().status())) {
            return Optional.of(new ReservationAttempt(previous.get().id(), items));
        }
        UUID operationId = UUID.randomUUID();
        int claimed = jdbc.sql("""
                INSERT INTO operation_requests (operation_id, tenant_id, operation_type, request_key,
                    request_hash, actor_user_id, status)
                VALUES (:id, :tenant, 'RESERVE_ORDER', :key, encode(sha256(convert_to(:key, 'UTF8')), 'hex'),
                    :actor, 'PROCESSING')
                ON CONFLICT (tenant_id, operation_type, request_key) DO UPDATE
                SET operation_id = EXCLUDED.operation_id, status = 'PROCESSING', updated_at = CURRENT_TIMESTAMP
                WHERE operation_requests.status = 'FAILED'
                """).param("id", operationId).param("tenant", tenantId)
                .param("key", orderId.toString()).param("actor", actorId).update();
        if (claimed == 0) {
            throw new Conflict("Order reservation needs reconciliation");
        }
        return Optional.of(new ReservationAttempt(operationId, items));
    }

    @Override
    @Transactional
    public void finishConfirmation(UUID tenantId, UUID actorId, UUID orderId, UUID operationId, UUID reservationId) {
        Order order = lockOrder(tenantId, orderId);
        requireCreator(order, actorId);
        if (reservationId != null && reservationId.equals(order.reservationId())
                && "AWAITING_PAYMENT".equals(order.status())) {
            return;
        }
        int updated = jdbc.sql("""
                UPDATE operation_requests SET status = :status, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND operation_type = 'RESERVE_ORDER' AND request_key = :key
                  AND operation_id = :id AND status = 'PROCESSING'
                """).param("status", reservationId == null ? "FAILED" : "SUCCEEDED")
                .param("tenant", tenantId).param("key", orderId.toString()).param("id", operationId).update();
        if (updated == 0 || !"DRAFT".equals(order.status())) {
            throw new Conflict("Reservation attempt is no longer active");
        }
        if (reservationId == null) {
            return;
        }
        orderSql("""
                UPDATE orders SET status = 'AWAITING_PAYMENT', reservation_id = :reservation,
                    confirmed_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND order_id = :order
                """, tenantId, orderId).param("reservation", reservationId).update();
        history(tenantId, actorId, orderId, "CONFIRM_ORDER", "DRAFT", "AWAITING_PAYMENT");
    }

    @Override
    @Transactional
    public void repriceDraft(UUID tenantId, UUID actorId, UUID orderId, UUID operationId, List<PriceChange> changes) {
        finishConfirmation(tenantId, actorId, orderId, operationId, null);
        int changed = 0;
        for (PriceChange line : changes) {
            if (line.currentSellingPrice() == null || line.currentSellingPrice().signum() < 0
                    || line.orderItemId() == null || line.productId() == null
                    || !"ACTIVE".equals(line.currentProductStatus())) {
                continue;
            }
            changed += orderSql("""
                    UPDATE order_items i SET unit_price = :price, gross_line_amount = ROUND(i.quantity * :price, 2),
                        product_version_snapshot = :version, updated_at = CURRENT_TIMESTAMP
                    WHERE i.tenant_id = :tenant AND i.order_id = :order AND i.order_item_id = :item AND i.product_id = :product
                      AND :price < 10000000000000000 AND ROUND(i.quantity * :price, 2) >= i.line_discount_amount
                      AND ROUND(i.quantity * :price, 2) + COALESCE((
                          SELECT SUM(other.gross_line_amount) FROM order_items other
                          WHERE other.tenant_id = :tenant AND other.order_id = :order AND other.order_item_id <> :item
                      ), 0) < 10000000000000000
                    """, tenantId, orderId).param("price", line.currentSellingPrice())
                    .param("version", line.currentProductVersion()).param("item", line.orderItemId())
                    .param("product", line.productId()).update();
        }
        if (changed > 0) {
            orderSql("""
                    UPDATE orders SET gross_amount = (
                        SELECT SUM(gross_line_amount) FROM order_items WHERE tenant_id = :tenant AND order_id = :order
                    ), updated_at = CURRENT_TIMESTAMP WHERE tenant_id = :tenant AND order_id = :order
                    """, tenantId, orderId).update();
            history(tenantId, actorId, orderId, "REFRESH_PRICES", "DRAFT", "DRAFT");
        }
    }

    @Override
    @Transactional
    public Closure prepareCancellation(UUID tenantId, UUID actorId, UUID orderId, String reason, boolean revise) {
        Order order = lockOrder(tenantId, orderId);
        if (revise) requireCreator(order, actorId);
        Optional<Closure> previous = closure(tenantId, actorId, orderId, revise, order);
        if (previous.isPresent()) return previous.get();
        if (revise) requireCancellableReservation(order);
        if ("CANCELLED".equals(order.status())) {
            return new Closure(null, null, false);
        }
        if ("DRAFT".equals(order.status())) {
            if (order.hasPayment() || order.reservationId() != null
                    || attempt(tenantId, orderId).filter(value -> "PROCESSING".equals(value.status())).isPresent()) {
                throw new Conflict("Order reservation needs reconciliation");
            }
            writeCancellation(tenantId, actorId, orderId, reason, order.status());
            return new Closure(null, null, false);
        }
        requireCancellableReservation(order);
        return new Closure(order.reservationId(), null, false);
    }

    private Optional<Closure> closure(UUID tenant, UUID actor, UUID id, boolean revise, Order order) {
        return orderSql("""
                SELECT actor_user_id, request_hash, status, result_data->>'draft' AS draft,
                       result_data->>'released' AS released
                FROM operation_requests WHERE tenant_id=:tenant AND operation_type='CLOSE_ORDER'
                  AND request_key=CAST(:order AS text)
                """, tenant, id).query((row, index) -> {
            if ("SUCCEEDED".equals(row.getString("status")) && !revise) return new Closure(null, null, true);
            if (!actor.equals(row.getObject("actor_user_id", UUID.class))
                    || !(revise ? "REVISE" : "CANCEL").equals(row.getString("request_hash"))) {
                throw new Conflict("Đơn đang được xử lý bởi một yêu cầu khác.");
            }
            String draft = row.getString("draft");
            if (draft != null) return new Closure(null, UUID.fromString(draft), true);
            requireCancellableReservation(order);
            return new Closure(order.reservationId(), null, row.getBoolean("released"));
        }).optional();
    }

    @Override
    @Transactional
    public Closure claimClosure(UUID tenant, UUID actor, UUID id, boolean revise) {
        Order order = lockOrder(tenant, id);
        // Another caller may have finished while this caller checked QR status.
        Optional<Closure> existing = closure(tenant, actor, id, revise, order);
        if (existing.isPresent()) return existing.get();
        requireCancellableReservation(order);
        boolean pending = orderSql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests
                    WHERE tenant_id=:tenant AND operation_type IN ('QR_CHECKOUT','CASH_CHECKOUT')
                      AND (request_key=CAST(:order AS text) OR request_key LIKE CAST(:order AS text)||':%')
                      AND status <> 'FAILED')
                """, tenant, id).query(Boolean.class).single();
        if (pending) throw new Conflict("Cần kiểm tra lại giao dịch thanh toán đang xử lý.");
        orderSql("""
                INSERT INTO operation_requests(tenant_id, operation_type, request_key, request_hash, actor_user_id, status)
                VALUES (:tenant, 'CLOSE_ORDER', CAST(:order AS text), :kind, :actor, 'PROCESSING')
                """, tenant, id).param("kind", revise ? "REVISE" : "CANCEL").param("actor", actor).update();
        return new Closure(order.reservationId(), null, false);
    }

    @Override
    public void recordRelease(UUID tenant, UUID id) {
        orderSql("""
                UPDATE operation_requests SET result_data=jsonb_build_object('released', true), updated_at=now()
                WHERE tenant_id=:tenant AND operation_type='CLOSE_ORDER' AND request_key=CAST(:order AS text)
                  AND status='PROCESSING'
                """, tenant, id).update();
    }

    @Override
    @Transactional
    public UUID finishCancellation(UUID tenant, UUID actor, UUID id, UUID reservation, String reason, boolean revise) {
        Order order = lockOrder(tenant, id);
        Closure current = closure(tenant, actor, id, revise, order).orElseThrow(NotFound::new);
        if (current.reservation() == null) return current.draft();
        if (!current.released() || !Objects.equals(reservation, order.reservationId())) {
            throw new Conflict("Chưa xác nhận giải phóng giữ hàng.");
        }
        writeCancellation(tenant, actor, id, reason, order.status());
        UUID draft = revise ? copyDraft(tenant, actor, id) : null;
        orderSql("""
                UPDATE operation_requests SET status='SUCCEEDED', updated_at=now(),
                    result_data=jsonb_build_object('draft', CAST(:draft AS uuid), 'released', true)
                WHERE tenant_id=:tenant AND operation_type='CLOSE_ORDER' AND request_key=CAST(:order AS text)
                """, tenant, id).param("draft", draft).update();
        return draft;
    }

    private UUID copyDraft(UUID tenant, UUID actor, UUID id) {
        UUID draft = UUID.randomUUID();
        orderSql("""
                INSERT INTO orders(order_id, tenant_id, order_number, customer_id, created_by, status,
                                   gross_amount, discount_amount, currency)
                SELECT :draft, tenant_id, :number, customer_id, created_by, 'DRAFT', gross_amount, discount_amount, currency
                FROM orders WHERE tenant_id=:tenant AND order_id=:order
                """, tenant, id).param("draft", draft).param("number", "POS-" + draft).update();
        orderSql("""
                INSERT INTO order_items(order_item_id, tenant_id, order_id, product_id, sku_snapshot,
                    product_name_snapshot, unit_snapshot, quantity_scale_snapshot, product_version_snapshot,
                    quantity, unit_price, gross_line_amount, line_discount_amount)
                SELECT gen_random_uuid(), tenant_id, :draft, product_id, sku_snapshot, product_name_snapshot,
                    unit_snapshot, quantity_scale_snapshot, product_version_snapshot, quantity, unit_price,
                    gross_line_amount, line_discount_amount
                FROM order_items WHERE tenant_id=:tenant AND order_id=:order
                """, tenant, id).param("draft", draft).update();
        history(tenant, actor, draft, "CREATE_ORDER", null, "DRAFT");
        return draft;
    }

    private Optional<Attempt> attempt(UUID tenantId, UUID orderId) {
        return jdbc.sql("""
                SELECT operation_id, status FROM operation_requests
                WHERE tenant_id = :tenant AND operation_type = 'RESERVE_ORDER' AND request_key = :key
                """).param("tenant", tenantId).param("key", orderId.toString())
                .query((row, index) -> new Attempt(row.getObject("operation_id", UUID.class), row.getString("status")))
                .optional();
    }

    // Caller holds the same order lock used when claiming a cancellation or revision.
    static void requireNoClosure(JdbcClient jdbc, UUID tenant, UUID order) {
        if (jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests WHERE tenant_id=:tenant
                    AND operation_type='CLOSE_ORDER' AND request_key=:key AND status='PROCESSING')
                """).param("tenant", tenant).param("key", order.toString()).query(Boolean.class).single()) {
            throw DomainException.conflict("ORDER_CLOSING", "Đơn đang được hủy hoặc chuyển sang nháp mới.");
        }
    }

    private Order lockOrder(UUID tenantId, UUID orderId) {
        return orderSql("""
                SELECT status, created_by, reservation_id, (payment_id IS NOT NULL OR paid_at IS NOT NULL) AS has_payment
                FROM orders WHERE tenant_id = :tenant AND order_id = :order FOR UPDATE
                """, tenantId, orderId)
                .query((row, index) -> new Order(row.getString("status"), row.getObject("created_by", UUID.class),
                        row.getObject("reservation_id", UUID.class), row.getBoolean("has_payment")))
                .optional().orElseThrow(NotFound::new);
    }

    private static void requireCreator(Order order, UUID actorId) {
        if (!actorId.equals(order.creator())) {
            throw new NotFound();
        }
    }

    private static void requireCancellableReservation(Order order) {
        if (!"AWAITING_PAYMENT".equals(order.status()) || order.hasPayment() || order.reservationId() == null) {
            throw new Conflict("Order is not eligible for cancellation before payment");
        }
    }

    private void writeCancellation(UUID tenantId, UUID actorId, UUID orderId, String reason, String oldStatus) {
        orderSql("""
                UPDATE orders SET status = 'CANCELLED', cancellation_reason = :reason,
                    cancelled_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND order_id = :order
                """, tenantId, orderId).param("reason", reason).update();
        history(tenantId, actorId, orderId, "CANCEL_ORDER", oldStatus, "CANCELLED");
    }

    private void history(UUID tenantId, UUID actorId, UUID orderId, String action, String oldStatus, String newStatus) {
        orderSql("""
                INSERT INTO order_history (history_id, tenant_id, order_id, action, old_status, new_status,
                    actor_user_id, occurred_at)
                VALUES (:id, :tenant, :order, :action, :oldStatus, :newStatus, :actor, CURRENT_TIMESTAMP)
                """, tenantId, orderId).param("id", UUID.randomUUID()).param("action", action)
                .param("oldStatus", oldStatus).param("newStatus", newStatus).param("actor", actorId).update();
    }

    private JdbcClient.StatementSpec orderSql(String sql, UUID tenantId, UUID orderId) {
        return jdbc.sql(sql).param("tenant", tenantId).param("order", orderId);
    }

    private record Order(String status, UUID creator, UUID reservationId, boolean hasPayment) {
    }

    private record Attempt(UUID id, String status) {
    }
}
