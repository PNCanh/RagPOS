package com.ragpos.payment_service.adapter.out.persistence;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.payment_service.application.command.CashPayment;
import com.ragpos.payment_service.application.command.CashPayment.CloseOutcome;
import com.ragpos.payment_service.application.command.CashPayment.CloseResult;
import com.ragpos.payment_service.application.command.CashPayment.Outcome;
import com.ragpos.payment_service.application.command.CashPayment.Request;
import com.ragpos.payment_service.application.command.CashPayment.Result;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class CashPaymentPersistence implements CashPayment.Store {

    private final JdbcClient jdbc;

    CashPaymentPersistence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Result begin(Request request, boolean inventoryAvailable) {
        lockOrder(request.tenantId(), request.orderId());
        String hash = jdbc.sql("SELECT encode(sha256(convert_to(:input, 'UTF8')), 'hex')")
                .param("input", request.fingerprintInput()).query(String.class).single();
        Optional<Attempt> previous = find(request);
        if (previous.isPresent()) {
            return replay(previous.get(), hash, inventoryAvailable);
        }
        if (wasPaid(request.tenantId(), request.orderId())) {
            return new Result(Outcome.ALREADY_PAID);
        }
        boolean closed = isClosed(request.tenantId(), request.orderId());
        if (!closed && hasPending(request.tenantId(), request.orderId(), false)) {
            return new Result(Outcome.PAYMENT_PENDING);
        }
        if (!closed && !inventoryAvailable) {
            return new Result(Outcome.UNAVAILABLE);
        }
        int inserted = cashSql("""
                INSERT INTO operation_requests (tenant_id, operation_type, request_key, request_hash,
                    actor_user_id, status, result_data)
                VALUES (:tenant, 'COLLECT_CASH', :key, :hash, :actor, :status,
                    jsonb_build_object('order_id', CAST(:orderId AS uuid)))
                ON CONFLICT (tenant_id, operation_type, request_key) DO NOTHING
                """, request).param("hash", hash).param("actor", request.actorId())
                .param("status", closed ? "FAILED" : "PROCESSING").param("orderId", request.orderId()).update();
        if (inserted == 0) {
            return replay(find(request).orElseThrow(), hash, inventoryAvailable);
        }
        return new Result(closed ? Outcome.CASH_REFUSED : Outcome.CHECK_RESERVATION);
    }

    @Override
    @Transactional
    public Result finish(Request request, boolean guaranteed) {
        lockOrder(request.tenantId(), request.orderId());
        Attempt attempt = find(request).orElseThrow();
        if (attempt.result().outcome() != Outcome.CHECK_RESERVATION) {
            return attempt.result();
        }
        if (!guaranteed) {
            cashSql("""
                    UPDATE operation_requests SET status = 'FAILED', updated_at = CURRENT_TIMESTAMP
                    WHERE tenant_id = :tenant AND operation_type = 'COLLECT_CASH' AND request_key = :key
                    """, request).update();
            return new Result(Outcome.CASH_REFUSED);
        }
        UUID paymentId = UUID.randomUUID();
        var paidAt = orderSql("""
                INSERT INTO payments (payment_id, tenant_id, order_id, initiated_by, confirmed_by,
                    method, status, amount, currency, cash_received, paid_at)
                VALUES (:payment, :tenant, :orderId, :actor, :actor, :method, 'SUCCEEDED',
                    :amount, :currency, :cashReceived, CURRENT_TIMESTAMP)
                RETURNING paid_at
                """, request.tenantId(), request.orderId()).param("payment", paymentId)
                .param("actor", request.actorId()).param("method", request.method()).param("amount", request.amount())
                .param("currency", request.currency()).param("cashReceived", request.cashReceived())
                .query(OffsetDateTime.class).single();
        cashSql("""
                UPDATE operation_requests SET status = 'SUCCEEDED', updated_at = CURRENT_TIMESTAMP,
                    result_data = result_data || jsonb_build_object('payment_id', CAST(:payment AS uuid),
                        'paid_at', CAST(:paidAt AS timestamptz))
                WHERE tenant_id = :tenant AND operation_type = 'COLLECT_CASH' AND request_key = :key
                """, request).param("payment", paymentId).param("paidAt", paidAt).update();
        return new Result(Outcome.PAID, paymentId, paidAt.toInstant());
    }

    @Override
    @Transactional
    public boolean closeUnpaid(UUID tenantId, UUID orderId, UUID actorId) {
        lockOrder(tenantId, orderId);
        if (wasPaid(tenantId, orderId) || hasPending(tenantId, orderId, false)) {
            return false;
        }
        markClosed(tenantId, orderId, actorId);
        return true;
    }

    @Override
    @Transactional
    public CloseResult verifyAndCloseUnpaid(UUID tenantId, UUID orderId) {
        lockOrder(tenantId, orderId);
        var paid = orderSql("""
                SELECT payment_id, paid_at FROM payments
                WHERE tenant_id = :tenant AND order_id = :orderId AND paid_at IS NOT NULL
                """, tenantId, orderId)
                .query((row, index) -> new CloseResult(CloseOutcome.PAID, row.getObject("payment_id", UUID.class),
                        row.getObject("paid_at", OffsetDateTime.class).toInstant())).optional();
        if (paid.isPresent()) {
            return paid.get();
        }
        if (hasPending(tenantId, orderId, true)) {
            return new CloseResult(CloseOutcome.UNKNOWN, null, null);
        }
        markClosed(tenantId, orderId, null);
        return new CloseResult(CloseOutcome.CLOSED_UNPAID, null, null);
    }

    private void markClosed(UUID tenantId, UUID orderId, UUID actorId) {
        orderSql("""
                INSERT INTO operation_requests (tenant_id, operation_type, request_key, request_hash,
                    actor_user_id, status)
                VALUES (:tenant, 'CLOSE_UNPAID', CAST(:orderId AS text),
                    encode(sha256(convert_to(CAST(:orderId AS text), 'UTF8')), 'hex'), :actor, 'SUCCEEDED')
                ON CONFLICT (tenant_id, operation_type, request_key) DO NOTHING
                """, tenantId, orderId).param("actor", actorId).update();
    }

    private void lockOrder(UUID tenantId, UUID orderId) {
        orderSql("""
                SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(
                    CAST(:tenant AS text) || ':' || CAST(:orderId AS text), 0))
                """, tenantId, orderId).query(Integer.class).single();
    }

    private boolean wasPaid(UUID tenantId, UUID orderId) {
        return orderSql("""
                SELECT EXISTS (SELECT 1 FROM payments
                    WHERE tenant_id = :tenant AND order_id = :orderId AND paid_at IS NOT NULL)
                """, tenantId, orderId).query(Boolean.class).single();
    }

    private boolean hasPending(UUID tenantId, UUID orderId, boolean includeOverdueQr) {
        return orderSql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests
                    WHERE tenant_id = :tenant AND operation_type = 'COLLECT_CASH'
                      AND status IN ('PROCESSING', 'NEEDS_RECONCILIATION')
                      AND result_data ->> 'order_id' = CAST(:orderId AS text))
                    OR EXISTS (SELECT 1 FROM payments
                    WHERE tenant_id = :tenant AND order_id = :orderId AND method = 'QR'
                      AND status = 'PENDING' AND (:includeOverdueQr OR expires_at > now()))
                """, tenantId, orderId).param("includeOverdueQr", includeOverdueQr).query(Boolean.class).single();
    }

    private boolean isClosed(UUID tenantId, UUID orderId) {
        return orderSql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests
                    WHERE tenant_id = :tenant AND operation_type = 'CLOSE_UNPAID'
                      AND request_key = CAST(:orderId AS text) AND status = 'SUCCEEDED')
                """, tenantId, orderId).query(Boolean.class).single();
    }

    @Override
    public Result lookup(UUID tenantId, UUID orderId, UUID operationId) {
        return find(tenantId, operationId)
                .filter(attempt -> orderId.equals(attempt.orderId()))
                .map(Attempt::result)
                .map(result -> result.outcome() == Outcome.CHECK_RESERVATION
                        ? new Result(Outcome.PAYMENT_PENDING) : result)
                .orElseGet(() -> new Result(Outcome.UNKNOWN));
    }

    private Optional<Attempt> find(Request request) {
        return find(request.tenantId(), request.operationId());
    }

    private Optional<Attempt> find(UUID tenantId, UUID operationId) {
        return jdbc.sql("""
                SELECT request_hash, status, (result_data ->> 'payment_id')::uuid AS payment_id,
                    (result_data ->> 'order_id')::uuid AS order_id,
                    (result_data ->> 'paid_at')::timestamptz AS paid_at
                FROM operation_requests
                WHERE tenant_id = :tenant AND operation_type = 'COLLECT_CASH' AND request_key = :key
                """).param("tenant", tenantId).param("key", operationId.toString()).query((row, index) -> {
                    Result result = switch (row.getString("status")) {
                        case "SUCCEEDED" -> new Result(Outcome.PAID, row.getObject("payment_id", UUID.class),
                                row.getObject("paid_at", OffsetDateTime.class).toInstant());
                        case "FAILED" -> new Result(Outcome.CASH_REFUSED);
                        case "PROCESSING" -> new Result(Outcome.CHECK_RESERVATION);
                        default -> new Result(Outcome.PAYMENT_PENDING);
                    };
                    return new Attempt(row.getString("request_hash"), row.getObject("order_id", UUID.class), result);
                }).optional();
    }

    private static Result replay(Attempt previous, String hash, boolean inventoryAvailable) {
        if (!hash.equals(previous.hash())) {
            return new Result(Outcome.OPERATION_MISMATCH);
        }
        if (previous.result().outcome() == Outcome.CHECK_RESERVATION && !inventoryAvailable) {
            return new Result(Outcome.UNAVAILABLE);
        }
        return previous.result();
    }

    private JdbcClient.StatementSpec orderSql(String sql, UUID tenantId, UUID orderId) {
        return jdbc.sql(sql).param("tenant", tenantId).param("orderId", orderId);
    }

    private JdbcClient.StatementSpec cashSql(String sql, Request request) {
        return jdbc.sql(sql).param("tenant", request.tenantId()).param("key", request.operationId().toString());
    }

    private record Attempt(String hash, UUID orderId, Result result) {
    }
}
