package com.ragpos.order_service.adapter.out.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.VerifyAndCloseUnpaid;
import com.ragpos.order_service.application.command.VerifyAndCloseUnpaid.Outcome;
import com.ragpos.order_service.application.command.VerifyAndCloseUnpaid.Request;
import com.ragpos.order_service.application.command.VerifyAndCloseUnpaid.Result;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class CloseUnpaidPersistence implements VerifyAndCloseUnpaid.Store {

    private final JdbcClient jdbc;

    CloseUnpaidPersistence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Optional<Result> begin(Request request) {
        Optional<Result> previous = find(request);
        if (previous.isPresent()) {
            return previous;
        }
        jdbc.sql("""
                SELECT 1 FROM orders
                WHERE tenant_id = :tenant AND order_id = :orderId AND reservation_id = :reservation
                FOR UPDATE
                """).param("tenant", request.tenantId()).param("orderId", request.orderId())
                .param("reservation", request.reservationId()).query(Integer.class).optional()
                .orElseThrow(() -> DomainException.notFound("RESERVATION_NOT_FOUND", "Order reservation not found."));
        sql("""
                INSERT INTO operation_requests (tenant_id, operation_type, request_key, request_hash, status)
                VALUES (:tenant, 'VERIFY_CLOSE_UNPAID', :key, :hash, 'PROCESSING')
                ON CONFLICT (tenant_id, operation_type, request_key) DO NOTHING
                """, request).param("hash", fingerprint(request)).update();
        return find(request);
    }

    @Override
    @Transactional
    public Result finish(Request request, Result result) {
        sql("""
                UPDATE operation_requests SET status = 'SUCCEEDED', updated_at = CURRENT_TIMESTAMP,
                    result_data = jsonb_build_object('outcome', CAST(:outcome AS text),
                        'payment_id', CAST(:paymentId AS uuid), 'paid_at', CAST(:paidAt AS timestamptz))
                WHERE tenant_id = :tenant AND operation_type = 'VERIFY_CLOSE_UNPAID' AND request_key = :key
                  AND request_hash = :hash AND status = 'PROCESSING'
                """, request).param("hash", fingerprint(request)).param("outcome", result.outcome().name())
                .param("paymentId", result.paymentId())
                .param("paidAt", result.paidAt() == null ? null : result.paidAt().atOffset(ZoneOffset.UTC)).update();
        return find(request).orElseThrow();
    }

    private Optional<Result> find(Request request) {
        return sql("""
                SELECT request_hash, result_data ->> 'outcome' AS outcome,
                    CAST(result_data ->> 'payment_id' AS uuid) AS payment_id,
                    CAST(result_data ->> 'paid_at' AS timestamptz) AS paid_at
                FROM operation_requests
                WHERE tenant_id = :tenant AND operation_type = 'VERIFY_CLOSE_UNPAID' AND request_key = :key
                """, request).query((row, index) -> {
                    if (!fingerprint(request).equals(row.getString("request_hash"))) {
                        throw DomainException.conflict("IDEMPOTENCY_KEY_REUSED", "Key belongs to another request.");
                    }
                    String outcome = row.getString("outcome");
                    if (outcome == null) {
                        return Result.unknown();
                    }
                    var paidAt = row.getObject("paid_at", OffsetDateTime.class);
                    return new Result(Outcome.valueOf(outcome), row.getObject("payment_id", UUID.class),
                            paidAt == null ? null : paidAt.toInstant());
                }).optional().filter(result -> result.outcome() != Outcome.UNKNOWN);
    }

    private JdbcClient.StatementSpec sql(String statement, Request request) {
        return jdbc.sql(statement).param("tenant", request.tenantId()).param("key", request.key());
    }

    private static String fingerprint(Request request) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (request.orderId() + ":" + request.reservationId()).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
