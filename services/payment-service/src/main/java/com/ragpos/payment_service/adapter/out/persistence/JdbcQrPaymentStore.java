package com.ragpos.payment_service.adapter.out.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.application.command.QrPayments;
import com.ragpos.payment_service.application.command.QrPayments.Applied;
import com.ragpos.payment_service.application.command.QrPayments.Create;
import com.ragpos.payment_service.application.command.QrPayments.ProviderEvent;
import com.ragpos.payment_service.application.command.QrPayments.Transition;
import com.ragpos.payment_service.application.port.out.PaymentProviderPort;
import com.ragpos.payment_service.application.query.PaymentView;
import com.ragpos.payment_service.application.query.WebhookResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * QR payments on the existing payment_db tables. Every write that can race with cash collection takes the
 * same per-order advisory lock as {@code CashPaymentPersistence}: hashtextextended(tenant || ':' || order).
 */
@Repository
class JdbcQrPaymentStore implements QrPayments.Store {

    private static final Logger log = LoggerFactory.getLogger(JdbcQrPaymentStore.class);
    private static final String OPERATION_TYPE = "QR_PAYMENT_CREATE";
    private static final String COLUMNS = """
            payment_id, tenant_id, order_id, method, status, amount, currency, cash_received, provider_name,
            provider_transaction_id, qr_payload, expires_at, paid_at, created_at
            """;

    private final JdbcClient jdbc;
    private final ObjectProvider<IdempotencyService> idempotency;
    /** Empty while no QR provider is configured; {@code QrPayments.create} answers 503 before reaching the store. */
    private final Optional<PaymentProviderPort> provider;

    JdbcQrPaymentStore(JdbcClient jdbc, ObjectProvider<IdempotencyService> idempotency,
                       Optional<PaymentProviderPort> provider) {
        this.jdbc = jdbc;
        this.idempotency = idempotency;
        this.provider = provider;
    }

    @Override
    @Transactional
    public PaymentView create(Create command) {
        IdempotencyService operations = idempotency.getObject();
        IdempotentRequest request = new IdempotentRequest(command.tenantId(), OPERATION_TYPE, command.idempotencyKey(),
                operations.hash(command.actorId(), new Fingerprint(command.orderId(), command.reservationId(),
                        command.amount().toPlainString(), command.currency())),
                command.actorId(), command.sourceService());
        Created created = operations.execute(request, Created.class, operationId -> open(command));
        return find(command.tenantId(), created.paymentId()).orElseThrow();
    }

    private Created open(Create command) {
        UUID tenantId = command.tenantId();
        UUID orderId = command.orderId();
        lockOrder(tenantId, orderId);
        if (orderSql("""
                SELECT EXISTS (SELECT 1 FROM payments
                    WHERE tenant_id = :tenant AND order_id = :orderId AND paid_at IS NOT NULL)
                """, tenantId, orderId).query(Boolean.class).single()) {
            throw DomainException.conflict("PAYMENT_ALREADY_COLLECTED", "Đơn hàng này đã được thu tiền.");
        }
        if (orderSql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests
                    WHERE tenant_id = :tenant AND operation_type = 'CLOSE_UNPAID'
                      AND request_key = CAST(:orderId AS text) AND status = 'SUCCEEDED')
                """, tenantId, orderId).query(Boolean.class).single()) {
            throw DomainException.conflict("ORDER_CLOSED", "Đơn hàng đã đóng, không thể tạo QR.");
        }
        if (orderSql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests
                    WHERE tenant_id = :tenant AND operation_type = 'COLLECT_CASH'
                      AND status IN ('PROCESSING', 'NEEDS_RECONCILIATION')
                      AND result_data ->> 'order_id' = CAST(:orderId AS text))
                """, tenantId, orderId).query(Boolean.class).single()) {
            throw DomainException.conflict("CASH_PAYMENT_PENDING", "Đơn hàng đang được thu tiền mặt.");
        }
        orderSql("""
                UPDATE payments SET status = 'EXPIRED', updated_at = now()
                WHERE tenant_id = :tenant AND order_id = :orderId AND method = 'QR' AND status = 'PENDING'
                  AND expires_at <= now()
                """, tenantId, orderId).update();
        Optional<PaymentView> open = orderSql("SELECT " + COLUMNS + """
                FROM payments
                WHERE tenant_id = :tenant AND order_id = :orderId AND method = 'QR' AND status = 'PENDING'
                ORDER BY created_at DESC LIMIT 1
                """, tenantId, orderId).query(JdbcQrPaymentStore::view).optional();
        if (open.isPresent()) {
            PaymentView pending = open.get();
            if (pending.amount().compareTo(command.amount()) == 0 && pending.currency().equals(command.currency())) {
                return new Created(pending.paymentId());
            }
            throw DomainException.conflict("QR_PAYMENT_PENDING", "Đơn hàng đang có mã QR khác chờ thanh toán.");
        }
        UUID paymentId = UUID.randomUUID();
        PaymentProviderPort acquirer = provider.orElseThrow();
        PaymentProviderPort.QrSession session = acquirer.createQrSession(paymentId, orderId, command.amount(),
                command.currency());
        orderSql("""
                INSERT INTO payments (payment_id, tenant_id, order_id, initiated_by, method, status, amount, currency,
                    provider_name, provider_transaction_id, qr_payload, expires_at)
                VALUES (:payment, :tenant, :orderId, :actor, 'QR', 'PENDING', :amount, :currency,
                    :provider, :transaction, :qr, :expiresAt)
                """, tenantId, orderId).param("payment", paymentId).param("actor", command.actorId())
                .param("amount", command.amount()).param("currency", command.currency())
                .param("provider", acquirer.name()).param("transaction", session.transactionId())
                .param("qr", session.qrPayload())
                .param("expiresAt", OffsetDateTime.ofInstant(session.expiresAt(), java.time.ZoneOffset.UTC)).update();
        return new Created(paymentId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PaymentView> find(UUID tenantId, UUID paymentId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payments WHERE tenant_id = :tenant AND payment_id = :payment")
                .param("tenant", tenantId).param("payment", paymentId).query(JdbcQrPaymentStore::view).optional();
    }

    @Override
    @Transactional
    public Optional<Transition> refresh(UUID tenantId, UUID paymentId) {
        boolean expired = jdbc.sql("""
                UPDATE payments SET status = 'EXPIRED', updated_at = now()
                WHERE tenant_id = :tenant AND payment_id = :payment AND method = 'QR' AND status = 'PENDING'
                  AND expires_at <= now()
                """).param("tenant", tenantId).param("payment", paymentId).update() > 0;
        return find(tenantId, paymentId).map(view -> new Transition(view, expired));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PaymentView> byOrder(UUID tenantId, UUID orderId) {
        return orderSql("SELECT " + COLUMNS + """
                FROM payments WHERE tenant_id = :tenant AND order_id = :orderId ORDER BY created_at DESC
                """, tenantId, orderId).query(JdbcQrPaymentStore::view).list();
    }

    @Override
    @Transactional
    public Transition expire(UUID tenantId, UUID paymentId) {
        PaymentView current = find(tenantId, paymentId)
                .orElseThrow(() -> DomainException.notFound("PAYMENT_NOT_FOUND", "Không tìm thấy giao dịch thanh toán."));
        if (!"QR".equals(current.method())) {
            throw DomainException.badRequest("NOT_QR", "Chỉ hủy được giao dịch QR.");
        }
        lockOrder(tenantId, current.orderId());
        PaymentView locked = lockPayment(paymentId);
        switch (locked.status()) {
            case "PENDING" -> {
                setStatus(paymentId, "EXPIRED");
                return new Transition(find(tenantId, paymentId).orElseThrow(), true);
            }
            case "EXPIRED", "FAILED" -> {
                return new Transition(locked, false);
            }
            default -> throw DomainException.conflict("PAYMENT_NOT_PENDING",
                    "Giao dịch đã kết thúc (" + locked.status() + "), không thể hủy.");
        }
    }

    @Override
    @Transactional
    public List<PaymentView> expireOverdue(int limit) {
        return jdbc.sql("""
                UPDATE payments SET status = 'EXPIRED', updated_at = now()
                WHERE payment_id IN (
                    SELECT payment_id FROM payments
                    WHERE method = 'QR' AND status = 'PENDING' AND expires_at <= now()
                    ORDER BY expires_at LIMIT :limit FOR UPDATE SKIP LOCKED)
                RETURNING
                """ + COLUMNS).param("limit", limit).query(JdbcQrPaymentStore::view).list();
    }

    @Override
    @Transactional
    public Applied applyProviderResult(String providerName, ProviderEvent event, String rawBody) {
        Optional<PaymentView> target = jdbc.sql("SELECT " + COLUMNS + """
                FROM payments WHERE provider_name = :provider AND provider_transaction_id = :transaction
                """).param("provider", providerName).param("transaction", event.transactionId())
                .query(JdbcQrPaymentStore::view).optional();
        if (target.isEmpty()) {
            Optional<UUID> stored = record(providerName, event, rawBody, null, null);
            if (stored.isEmpty()) {
                return new Applied(new WebhookResult(200, "DUPLICATE_IGNORED", null, null), null);
            }
            finish(stored.get(), "REJECTED", "UNKNOWN_TRANSACTION");
            return new Applied(new WebhookResult(404, "UNKNOWN_TRANSACTION", null, null), null);
        }
        UUID tenantId = target.get().tenantId();
        UUID orderId = target.get().orderId();
        UUID paymentId = target.get().paymentId();
        lockOrder(tenantId, orderId);
        PaymentView payment = lockPayment(paymentId);
        Optional<UUID> stored = record(providerName, event, rawBody, tenantId, paymentId);
        if (stored.isEmpty()) {
            return new Applied(new WebhookResult(200, "DUPLICATE_IGNORED", paymentId, payment.status()), null);
        }
        UUID notificationId = stored.get();
        String requested = event.status() == null ? "" : event.status().trim().toUpperCase();
        if (!"PENDING".equals(payment.status())) {
            if ("SUCCEEDED".equals(requested)) {
                log.warn("Late QR success rejected for manual handling: payment={} order={} status={} event={}",
                        paymentId, orderId, payment.status(), event.eventId());
            }
            finish(notificationId, "REJECTED", "PAYMENT_NOT_PENDING");
            return new Applied(new WebhookResult(200, "PAYMENT_NOT_PENDING", paymentId, payment.status()), null);
        }
        if (event.amount() == null || event.amount().compareTo(payment.amount()) != 0
                || (event.currency() != null && !event.currency().trim().equalsIgnoreCase(payment.currency()))) {
            finish(notificationId, "REJECTED", "AMOUNT_MISMATCH");
            return new Applied(new WebhookResult(409, "AMOUNT_MISMATCH", paymentId, payment.status()), null);
        }
        if (!List.of("SUCCEEDED", "FAILED", "EXPIRED").contains(requested)) {
            finish(notificationId, "REJECTED", "UNSUPPORTED_STATUS");
            return new Applied(new WebhookResult(400, "UNSUPPORTED_STATUS", paymentId, payment.status()), null);
        }
        if ("SUCCEEDED".equals(requested)) {
            String late = lateReason(tenantId, orderId, paymentId);
            if (late != null) {
                // PM decision: a success that arrives after the QR expired or the order closed is not applied.
                setStatus(paymentId, "EXPIRED");
                finish(notificationId, "REJECTED", late);
                log.warn("Late QR success rejected for manual handling: payment={} order={} reason={} event={}",
                        paymentId, orderId, late, event.eventId());
                PaymentView expired = find(tenantId, paymentId).orElseThrow();
                return new Applied(new WebhookResult(200, late, paymentId, expired.status()), expired);
            }
            jdbc.sql("""
                    UPDATE payments SET status = 'SUCCEEDED', paid_at = now(), updated_at = now()
                    WHERE payment_id = :payment
                    """).param("payment", paymentId).update();
        } else {
            setStatus(paymentId, requested);
        }
        finish(notificationId, "APPLIED", null);
        PaymentView applied = find(tenantId, paymentId).orElseThrow();
        return new Applied(new WebhookResult(200, "APPLIED", paymentId, applied.status()), applied);
    }

    private String lateReason(UUID tenantId, UUID orderId, UUID paymentId) {
        return jdbc.sql("""
                SELECT COALESCE(CASE
                    WHEN (SELECT expires_at <= now() FROM payments WHERE payment_id = :payment) THEN 'QR_EXPIRED'
                    WHEN EXISTS (SELECT 1 FROM operation_requests
                        WHERE tenant_id = :tenant AND operation_type = 'CLOSE_UNPAID'
                          AND request_key = CAST(:orderId AS text) AND status = 'SUCCEEDED') THEN 'ORDER_CLOSED'
                    WHEN EXISTS (SELECT 1 FROM payments
                        WHERE tenant_id = :tenant AND order_id = :orderId AND paid_at IS NOT NULL) THEN 'ALREADY_PAID'
                END, '')
                """).param("payment", paymentId).param("tenant", tenantId).param("orderId", orderId)
                .query(String.class).optional().filter(reason -> !reason.isEmpty()).orElse(null);
    }

    /** Dedupe on (provider_name, provider_event_id): empty when the event was already stored. */
    private Optional<UUID> record(String providerName, ProviderEvent event, String rawBody, UUID tenantId,
                                  UUID paymentId) {
        return jdbc.sql("""
                INSERT INTO payment_notifications (notification_id, tenant_id, payment_id, provider_name,
                    provider_event_id, notification_type, verified, processing_status, payload, received_at)
                VALUES (:id, :tenant, :payment, :provider, :event, 'PAYMENT_RESULT', true, 'RECEIVED',
                    CAST(:payload AS jsonb), now())
                ON CONFLICT (provider_name, provider_event_id) DO NOTHING
                RETURNING notification_id
                """).param("id", UUID.randomUUID()).param("tenant", tenantId).param("payment", paymentId)
                .param("provider", providerName).param("event", event.eventId()).param("payload", rawBody)
                .query(UUID.class).optional();
    }

    private void finish(UUID notificationId, String status, String error) {
        jdbc.sql("""
                UPDATE payment_notifications SET processing_status = :status, error_message = :error,
                    processed_at = now()
                WHERE notification_id = :id
                """).param("status", status).param("error", error).param("id", notificationId).update();
    }

    private void setStatus(UUID paymentId, String status) {
        jdbc.sql("UPDATE payments SET status = :status, updated_at = now() WHERE payment_id = :payment")
                .param("status", status).param("payment", paymentId).update();
    }

    private PaymentView lockPayment(UUID paymentId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payments WHERE payment_id = :payment FOR UPDATE")
                .param("payment", paymentId).query(JdbcQrPaymentStore::view).single();
    }

    /** Same key and function as CashPaymentPersistence.lockOrder. */
    private void lockOrder(UUID tenantId, UUID orderId) {
        orderSql("""
                SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(
                    CAST(:tenant AS text) || ':' || CAST(:orderId AS text), 0))
                """, tenantId, orderId).query(Integer.class).single();
    }

    private JdbcClient.StatementSpec orderSql(String sql, UUID tenantId, UUID orderId) {
        return jdbc.sql(sql).param("tenant", tenantId).param("orderId", orderId);
    }

    private static PaymentView view(ResultSet row, int index) throws SQLException {
        return new PaymentView(row.getObject("payment_id", UUID.class), row.getObject("tenant_id", UUID.class),
                row.getObject("order_id", UUID.class), row.getString("method"), row.getString("status"),
                row.getBigDecimal("amount"), trim(row.getString("currency")), row.getBigDecimal("cash_received"),
                row.getString("provider_name"), row.getString("provider_transaction_id"), row.getString("qr_payload"),
                instant(row, "expires_at"), instant(row, "paid_at"), instant(row, "created_at"));
    }

    private static java.time.Instant instant(ResultSet row, String column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    record Fingerprint(UUID orderId, UUID reservationId, String amount, String currency) {
    }

    record Created(UUID paymentId) {
    }
}
