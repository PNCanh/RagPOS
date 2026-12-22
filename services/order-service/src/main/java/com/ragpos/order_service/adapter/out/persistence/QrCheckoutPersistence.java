package com.ragpos.order_service.adapter.out.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.QrCheckout;
import com.ragpos.order_service.application.command.QrCheckout.Attempt;
import com.ragpos.order_service.application.command.QrCheckout.Begin;
import com.ragpos.order_service.application.command.QrCheckout.Kind;
import com.ragpos.order_service.application.command.QrCheckout.OrderRef;
import com.ragpos.order_service.application.command.QrCheckout.OrderState;
import com.ragpos.order_service.application.command.QrCheckout.Paid;
import com.ragpos.order_service.application.command.QrCheckout.PaidResult;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * QR_CHECKOUT attempts in operation_requests. Every write locks the order row first ({@code SELECT ... FOR UPDATE},
 * the same lock CashCheckoutPersistence takes), so cash and QR on one order are serialised and a duplicate payment
 * result can never move the order twice.
 */
@Repository
class QrCheckoutPersistence implements QrCheckout.Store {

    private static final String ATTEMPT_COLUMNS = """
            operation_id, status, result_data ->> 'payment_id' AS payment_id, result_data ->> 'expires_at' AS expires_at
            """;

    private final JdbcClient jdbc;

    QrCheckoutPersistence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Begin begin(UUID tenant, UUID actor, UUID order, String keyHash) {
        Order current = lockOrder(tenant, order).orElseThrow(QrCheckoutPersistence::notFound);
        if (!actor.equals(current.createdBy())) {
            throw notFound();
        }
        OrderLifecyclePersistence.requireNoClosure(jdbc, tenant, order);
        List<Row> attempts = attemptSql("SELECT " + ATTEMPT_COLUMNS + ", request_hash FROM operation_requests "
                + "WHERE tenant_id = :tenant AND operation_type = 'QR_CHECKOUT' "
                + "AND (request_key = :key OR request_key LIKE :prefix) ORDER BY created_at, request_key",
                tenant, order).query((row, index) -> new Row(attempt(row), row.getString("request_hash"))).list();
        Optional<Attempt> processing = attempts.stream().map(Row::attempt)
                .filter(value -> "PROCESSING".equals(value.status())).findFirst();
        if (processing.isPresent()) {
            Attempt attempt = processing.get();
            boolean stale = attempt.paymentId() != null && attempt.expiresAt() != null
                    && !attempt.expiresAt().isAfter(Instant.now());
            return begin(stale ? Kind.STALE : Kind.LIVE, attempt, current);
        }
        Optional<Attempt> replay = attempts.stream().filter(value -> keyHash.equals(value.hash()))
                .map(Row::attempt).reduce((first, second) -> second);
        if (replay.isPresent()) {
            return begin(Kind.REPLAY, replay.get(), current);
        }
        if (!"AWAITING_PAYMENT".equals(current.status()) || current.paymentId() != null) {
            throw DomainException.conflict("ORDER_NOT_PAYABLE", "Đơn hàng không ở trạng thái chờ thanh toán.");
        }
        if (current.reservationId() == null) {
            throw DomainException.conflict("ORDER_NOT_RESERVED", "Đơn hàng chưa giữ hàng.");
        }
        boolean cashInFlight = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests
                    WHERE tenant_id = :tenant AND operation_type = 'CASH_CHECKOUT' AND request_key = :key
                      AND status IN ('PROCESSING', 'NEEDS_RECONCILIATION'))
                """).param("tenant", tenant).param("key", order.toString()).query(Boolean.class).single();
        if (cashInFlight) {
            throw DomainException.conflict("CASH_CHECKOUT_PENDING", "Đơn hàng đang được thu tiền mặt.");
        }
        UUID operationId = UUID.randomUUID();
        String requestKey = attempts.isEmpty() ? order.toString() : order + ":" + (attempts.size() + 1);
        jdbc.sql("""
                INSERT INTO operation_requests (operation_id, tenant_id, operation_type, request_key, request_hash,
                    actor_user_id, status, result_data)
                VALUES (:operation, :tenant, 'QR_CHECKOUT', :key, :hash, :actor, 'PROCESSING',
                    jsonb_build_object('reservation_id', CAST(:reservation AS uuid)))
                """).param("operation", operationId).param("tenant", tenant).param("key", requestKey)
                .param("hash", keyHash).param("actor", actor).param("reservation", current.reservationId()).update();
        return begin(Kind.NEW, new Attempt(operationId, "PROCESSING", null, null), current);
    }

    @Override
    @Transactional
    public void recordCreated(UUID tenant, UUID order, UUID operation, UUID payment, Instant expiresAt) {
        lockOrder(tenant, order);
        jdbc.sql("""
                UPDATE operation_requests
                SET result_data = COALESCE(result_data, '{}'::jsonb)
                        || jsonb_build_object('payment_id', CAST(:payment AS text), 'expires_at', CAST(:expires AS text)),
                    updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND operation_id = :operation AND operation_type = 'QR_CHECKOUT'
                  AND status = 'PROCESSING'
                """).param("payment", payment.toString())
                .param("expires", expiresAt == null ? null : expiresAt.toString())
                .param("tenant", tenant).param("operation", operation).update();
    }

    @Override
    @Transactional
    public void markFailed(UUID tenant, UUID order, UUID operation, String paymentStatus) {
        lockOrder(tenant, order);
        jdbc.sql("""
                UPDATE operation_requests
                SET status = 'FAILED', updated_at = CURRENT_TIMESTAMP,
                    result_data = COALESCE(result_data, '{}'::jsonb) || jsonb_build_object('payment_status', CAST(:state AS text))
                WHERE tenant_id = :tenant AND operation_id = :operation AND operation_type = 'QR_CHECKOUT'
                  AND status = 'PROCESSING'
                """).param("state", paymentStatus).param("tenant", tenant).param("operation", operation).update();
    }

    @Override
    @Transactional
    public void touch(UUID tenant, UUID operation) {
        jdbc.sql("""
                UPDATE operation_requests SET updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND operation_id = :operation AND status = 'PROCESSING'
                """).param("tenant", tenant).param("operation", operation).update();
    }

    @Override
    @Transactional
    public Optional<Attempt> attemptForPayment(UUID tenant, UUID order, UUID payment) {
        if (lockOrder(tenant, order).isEmpty()) {
            return Optional.empty();
        }
        Optional<Attempt> linked = attemptSql("SELECT " + ATTEMPT_COLUMNS + " FROM operation_requests "
                + "WHERE tenant_id = :tenant AND operation_type = 'QR_CHECKOUT' "
                + "AND (request_key = :key OR request_key LIKE :prefix) AND result_data ->> 'payment_id' = :payment",
                tenant, order).param("payment", payment.toString())
                .query((row, index) -> attempt(row)).optional();
        if (linked.isPresent()) {
            return linked;
        }
        // The result can arrive before the create response was recorded: link it to the unlinked live attempt.
        Optional<UUID> unlinked = attemptSql("SELECT operation_id FROM operation_requests "
                + "WHERE tenant_id = :tenant AND operation_type = 'QR_CHECKOUT' "
                + "AND (request_key = :key OR request_key LIKE :prefix) AND status = 'PROCESSING' "
                + "AND result_data ->> 'payment_id' IS NULL", tenant, order).query(UUID.class).optional();
        if (unlinked.isEmpty()) {
            return Optional.empty();
        }
        jdbc.sql("""
                UPDATE operation_requests
                SET result_data = COALESCE(result_data, '{}'::jsonb) || jsonb_build_object('payment_id', CAST(:payment AS text)),
                    updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND operation_id = :operation
                """).param("payment", payment.toString()).param("tenant", tenant)
                .param("operation", unlinked.get()).update();
        return Optional.of(new Attempt(unlinked.get(), "PROCESSING", payment, null));
    }

    @Override
    @Transactional
    public Paid recordPaid(UUID tenant, UUID order, UUID operation, UUID payment, Instant paidAt) {
        Order current = lockOrder(tenant, order).orElseThrow(QrCheckoutPersistence::notFound);
        UUID actor = actor(tenant, operation);
        if (payment.equals(current.paymentId())) {
            return new Paid("PAID_PENDING_STOCK".equals(current.status()) ? PaidResult.PAID : PaidResult.COMPLETED,
                    operation, current.reservationId(), actor);
        }
        UUID originalReservation = jdbc.sql("""
                SELECT CAST(result_data ->> 'reservation_id' AS uuid) FROM operation_requests
                WHERE tenant_id = :tenant AND operation_id = :operation AND operation_type = 'QR_CHECKOUT'
                """).param("tenant", tenant).param("operation", operation).query(UUID.class).optional()
                .orElse(current.reservationId());
        if (!"AWAITING_PAYMENT".equals(current.status()) || current.paymentId() != null
                || current.reservationId() == null || !current.reservationId().equals(originalReservation)) {
            setStatus(tenant, operation, "NEEDS_RECONCILIATION");
            return new Paid(PaidResult.REJECTED, operation, originalReservation, actor);
        }
        setStatus(tenant, operation, "SUCCEEDED");
        jdbc.sql("""
                UPDATE orders SET status = 'PAID_PENDING_STOCK', payment_id = :payment, paid_at = :paidAt,
                    updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND order_id = :order
                """).param("payment", payment).param("paidAt", paidAt.atOffset(ZoneOffset.UTC))
                .param("tenant", tenant).param("order", order).update();
        jdbc.sql("""
                INSERT INTO order_history (history_id, tenant_id, order_id, action, old_status, new_status,
                    actor_user_id, source_service, details, occurred_at)
                VALUES (:id, :tenant, :order, 'QR_PAYMENT_CONFIRMED', 'AWAITING_PAYMENT', 'PAID_PENDING_STOCK',
                    :actor, 'payment-service', jsonb_build_object('payment_id', CAST(:payment AS text)), CURRENT_TIMESTAMP)
                """).param("id", UUID.randomUUID()).param("tenant", tenant).param("order", order)
                .param("actor", actor).param("payment", payment.toString()).update();
        return new Paid(PaidResult.PAID, operation, current.reservationId(), actor);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Paid> pendingStock(UUID tenant, UUID order) {
        return jdbc.sql("""
                SELECT r.operation_id, r.actor_user_id, o.reservation_id
                FROM orders o JOIN operation_requests r ON r.tenant_id = o.tenant_id
                    AND r.operation_type = 'QR_CHECKOUT' AND r.status = 'SUCCEEDED'
                    AND (r.request_key = CAST(o.order_id AS text) OR r.request_key LIKE CAST(o.order_id AS text) || ':%')
                    AND r.result_data ->> 'payment_id' = CAST(o.payment_id AS text)
                WHERE o.tenant_id = :tenant AND o.order_id = :order AND o.status = 'PAID_PENDING_STOCK'
                """).param("tenant", tenant).param("order", order)
                .query((row, index) -> new Paid(PaidResult.PAID, row.getObject("operation_id", UUID.class),
                        row.getObject("reservation_id", UUID.class), row.getObject("actor_user_id", UUID.class)))
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Attempt> latest(UUID tenant, UUID order) {
        return attemptSql("SELECT " + ATTEMPT_COLUMNS + " FROM operation_requests "
                + "WHERE tenant_id = :tenant AND operation_type = 'QR_CHECKOUT' "
                + "AND (request_key = :key OR request_key LIKE :prefix) ORDER BY created_at DESC, request_key DESC LIMIT 1",
                tenant, order).query((row, index) -> attempt(row)).optional();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<OrderState> order(UUID tenant, UUID order) {
        return jdbc.sql("SELECT status, created_by FROM orders WHERE tenant_id = :tenant AND order_id = :order")
                .param("tenant", tenant).param("order", order)
                .query((row, index) -> new OrderState(row.getString("status"), row.getObject("created_by", UUID.class)))
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderRef> stuckPendingStock(int limit) {
        return jdbc.sql("""
                SELECT o.tenant_id, o.order_id, o.payment_id
                FROM orders o
                WHERE o.status = 'PAID_PENDING_STOCK' AND EXISTS (SELECT 1 FROM operation_requests r
                    WHERE r.tenant_id = o.tenant_id AND r.operation_type = 'QR_CHECKOUT' AND r.status = 'SUCCEEDED'
                      AND (r.request_key = CAST(o.order_id AS text) OR r.request_key LIKE CAST(o.order_id AS text) || ':%')
                      AND r.result_data ->> 'payment_id' = CAST(o.payment_id AS text))
                ORDER BY o.updated_at LIMIT :limit
                """).param("limit", limit).query((row, index) -> ref(row)).list();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderRef> unsettled(int idleSeconds, int limit) {
        return jdbc.sql("""
                SELECT tenant_id, CAST(split_part(request_key, ':', 1) AS uuid) AS order_id,
                       CAST(result_data ->> 'payment_id' AS uuid) AS payment_id
                FROM operation_requests
                WHERE operation_type = 'QR_CHECKOUT' AND status = 'PROCESSING'
                  AND result_data ->> 'payment_id' IS NOT NULL
                  AND updated_at < CURRENT_TIMESTAMP - make_interval(secs => :idle)
                ORDER BY updated_at LIMIT :limit
                """).param("idle", idleSeconds).param("limit", limit).query((row, index) -> ref(row)).list();
    }

    private static OrderRef ref(java.sql.ResultSet row) throws java.sql.SQLException {
        return new OrderRef(row.getObject("tenant_id", UUID.class), row.getObject("order_id", UUID.class),
                row.getObject("payment_id", UUID.class));
    }

    private Begin begin(Kind kind, Attempt attempt, Order order) {
        return new Begin(kind, attempt, order.reservationId(), order.total(), order.currency());
    }

    private void setStatus(UUID tenant, UUID operation, String status) {
        jdbc.sql("""
                UPDATE operation_requests SET status = :status, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND operation_id = :operation
                """).param("status", status).param("tenant", tenant).param("operation", operation).update();
    }

    private UUID actor(UUID tenant, UUID operation) {
        return jdbc.sql("SELECT actor_user_id FROM operation_requests WHERE tenant_id = :tenant AND operation_id = :operation")
                .param("tenant", tenant).param("operation", operation).query(UUID.class).optional().orElse(null);
    }

    private Optional<Order> lockOrder(UUID tenant, UUID order) {
        return jdbc.sql("""
                SELECT status, created_by, reservation_id, payment_id, total_amount, currency
                FROM orders WHERE tenant_id = :tenant AND order_id = :order FOR UPDATE
                """).param("tenant", tenant).param("order", order)
                .query((row, index) -> new Order(row.getString("status"), row.getObject("created_by", UUID.class),
                        row.getObject("reservation_id", UUID.class), row.getObject("payment_id", UUID.class),
                        row.getBigDecimal("total_amount"), row.getString("currency"))).optional();
    }

    private JdbcClient.StatementSpec attemptSql(String sql, UUID tenant, UUID order) {
        return jdbc.sql(sql).param("tenant", tenant).param("key", order.toString()).param("prefix", order + ":%");
    }

    private static Attempt attempt(java.sql.ResultSet row) throws java.sql.SQLException {
        String payment = row.getString("payment_id");
        String expires = row.getString("expires_at");
        Instant expiresAt = null;
        if (expires != null) {
            try {
                expiresAt = OffsetDateTime.parse(expires).toInstant();
            } catch (RuntimeException unparsable) {
                expiresAt = null;
            }
        }
        return new Attempt(row.getObject("operation_id", UUID.class), row.getString("status"),
                payment == null ? null : UUID.fromString(payment), expiresAt);
    }

    private static DomainException notFound() {
        return DomainException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
    }

    private record Order(String status, UUID createdBy, UUID reservationId, UUID paymentId, BigDecimal total,
                         String currency) {
    }

    private record Row(Attempt attempt, String hash) {
    }
}
