package com.ragpos.payment_service.adapter.out.persistence;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.outbox.OutboxPublisher;
import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.application.command.Refunds;
import com.ragpos.payment_service.application.command.Refunds.Create;
import com.ragpos.payment_service.application.command.Refunds.Line;
import com.ragpos.payment_service.application.query.RefundView;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Refunds on the existing payment_db tables ({@code refunds}, {@code refund_items}, {@code payments}).
 * The payment row is locked FOR UPDATE for the whole transaction, so concurrent refunds of one payment are
 * serialised and {@code refunded_amount + refund_reserved_amount <= amount} always holds (the CHECK constraint
 * is the last line of defence). The RefundSucceeded outbox row is written in the same transaction.
 */
@Repository
class JdbcRefundStore implements Refunds.Store {

    private static final String OPERATION_TYPE = "REFUND_CREATE";
    private static final String REFUND_COLUMNS = """
            refund_id, tenant_id, payment_id, order_id, return_id, status, amount, currency, reason, provider_name,
            provider_refund_id, allocation_status, requested_by, refunded_at, created_at, refund_method
            """;

    private final JdbcClient jdbc;
    private final ObjectProvider<IdempotencyService> idempotency;
    private final ObjectProvider<OutboxPublisher> outbox;
    private final ObjectProvider<JdbcTemplate> jdbcTemplate;
    private final ObjectProvider<ObjectMapper> objectMapper;

    JdbcRefundStore(JdbcClient jdbc, ObjectProvider<IdempotencyService> idempotency,
                    ObjectProvider<OutboxPublisher> outbox, ObjectProvider<JdbcTemplate> jdbcTemplate,
                    ObjectProvider<ObjectMapper> objectMapper) {
        this.jdbc = jdbc;
        this.idempotency = idempotency;
        this.outbox = outbox;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public RefundView create(Create command) {
        IdempotencyService operations = idempotency.getObject();
        IdempotentRequest request = new IdempotentRequest(command.tenantId(), OPERATION_TYPE, command.idempotencyKey(),
                operations.hash(command.actorId(), new Fingerprint(command.paymentId(), command.orderId(),
                        command.returnId(), command.amount().toPlainString(), command.currency(), command.reason(),
                        command.lines(), command.refundMethod())),
                command.actorId(), command.sourceService());
        Created created = operations.execute(request, Created.class, operationId -> open(command));
        return find(command.tenantId(), created.refundId()).orElseThrow();
    }

    private Created open(Create command) {
        UUID tenantId = command.tenantId();
        Payment payment = jdbc.sql("""
                SELECT order_id, status, amount, currency, provider_name, provider_transaction_id, paid_at,
                       refunded_amount, refund_reserved_amount
                FROM payments WHERE tenant_id = :tenant AND payment_id = :payment FOR UPDATE
                """).param("tenant", tenantId).param("payment", command.paymentId())
                .query((row, i) -> new Payment(row.getObject("order_id", UUID.class), row.getString("status"),
                        row.getBigDecimal("amount"), row.getString("currency").trim(), row.getString("provider_name"),
                        row.getObject("paid_at", OffsetDateTime.class) != null, row.getBigDecimal("refunded_amount"),
                        row.getBigDecimal("refund_reserved_amount")))
                .optional()
                .orElseThrow(() -> DomainException.notFound("PAYMENT_NOT_FOUND", "Không tìm thấy giao dịch thanh toán."));
        if (!payment.orderId().equals(command.orderId())) {
            throw DomainException.conflict("PAYMENT_ORDER_MISMATCH", "Giao dịch không thuộc đơn hàng này.");
        }
        if (!payment.collected() || !List.of("SUCCEEDED", "REFUND_PENDING", "REFUNDED").contains(payment.status())) {
            throw DomainException.conflict("PAYMENT_NOT_COLLECTED", "Chỉ hoàn tiền cho giao dịch đã thu thành công.");
        }
        if (command.currency() != null && !command.currency().equals(payment.currency())) {
            throw DomainException.conflict("CURRENCY_MISMATCH", "Tiền tệ hoàn phải trùng với giao dịch gốc.");
        }
        if (command.returnId() != null && jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM refunds WHERE tenant_id = :tenant AND return_id = :ret)
                """).param("tenant", tenantId).param("ret", command.returnId()).query(Boolean.class).single()) {
            throw DomainException.conflict("REFUND_ALREADY_EXISTS", "Phiếu trả hàng này đã có giao dịch hoàn tiền.");
        }
        BigDecimal committed = payment.refunded().add(payment.reserved());
        if (committed.add(command.amount()).compareTo(payment.amount()) > 0) {
            throw DomainException.conflict("REFUND_EXCEEDS_PAYMENT", "Tổng hoàn vượt số tiền đã thu (còn lại "
                    + payment.amount().subtract(committed).toPlainString() + ").");
        }
        UUID refundId = UUID.randomUUID();
        Instant refundedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        String providerName = payment.providerName() == null ? "CASH" : payment.providerName();
        // Refunds settle synchronously: no QR provider is wired since the mock was removed; a real one would
        // answer PENDING here.
        String providerRefundId = payment.providerName() == null ? null : "MRF-" + refundId;
        jdbc.sql("""
                INSERT INTO refunds (refund_id, tenant_id, payment_id, order_id, return_id, status, amount, currency,
                    reason, provider_name, provider_refund_id, requested_by, refunded_at, allocation_status, refund_method)
                VALUES (:refund, :tenant, :payment, :orderId, :ret, 'SUCCEEDED', :amount, :currency, :reason,
                    :provider, :providerRefund, :actor, :refundedAt, :allocation, :method)
                """).param("refund", refundId).param("tenant", tenantId).param("payment", command.paymentId())
                .param("orderId", command.orderId()).param("ret", command.returnId())
                .param("amount", command.amount()).param("currency", payment.currency())
                .param("reason", command.reason()).param("provider", providerName)
                .param("providerRefund", providerRefundId).param("actor", command.actorId())
                .param("refundedAt", OffsetDateTime.ofInstant(refundedAt, ZoneOffset.UTC))
                .param("allocation", command.allocationStatus()).param("method", command.refundMethod()).update();
        for (Line line : command.lines()) {
            jdbc.sql("""
                    INSERT INTO refund_items (refund_item_id, tenant_id, refund_id, order_id, order_item_id,
                        return_item_id, product_id, returned_quantity, allocated_amount)
                    VALUES (:id, :tenant, :refund, :orderId, :orderItem, :returnItem, :product, :quantity, :allocated)
                    """).param("id", UUID.randomUUID()).param("tenant", tenantId).param("refund", refundId)
                    .param("orderId", command.orderId()).param("orderItem", line.orderItemId())
                    .param("returnItem", line.returnItemId()).param("product", line.productId())
                    .param("quantity", line.returnedQuantity()).param("allocated", line.allocatedAmount()).update();
        }
        BigDecimal refundedTotal = payment.refunded().add(command.amount());
        jdbc.sql("""
                UPDATE payments SET refunded_amount = :refunded, status = :status, updated_at = now()
                WHERE tenant_id = :tenant AND payment_id = :payment
                """).param("refunded", refundedTotal)
                .param("status", refundedTotal.compareTo(payment.amount()) == 0 ? "REFUNDED" : "SUCCEEDED")
                .param("tenant", tenantId).param("payment", command.paymentId()).update();
        publisher().publish(tenantId, "RefundSucceeded", 1, "Refund", refundId,
                eventPayload(tenantId, refundId, command, refundedAt, payment.currency()));
        return new Created(refundId);
    }

    /** Same contract as report-service's SucceededRefund (camelCase); extra ids are ignored by the consumer. */
    private static Map<String, Object> eventPayload(UUID tenantId, UUID refundId, Create command, Instant refundedAt,
                                                    String currency) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenantId.toString());
        payload.put("refundId", refundId.toString());
        payload.put("paymentId", command.paymentId().toString());
        payload.put("orderId", command.orderId().toString());
        payload.put("returnId", command.returnId() == null ? null : command.returnId().toString());
        payload.put("refundedAt", refundedAt.toString());
        payload.put("amount", command.amount());
        payload.put("currency", currency);
        payload.put("refundMethod", command.refundMethod());
        List<Map<String, Object>> items = new ArrayList<>();
        for (Line line : command.lines()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("orderItemId", line.orderItemId().toString());
            item.put("productId", line.productId().toString());
            item.put("returnedQuantity", line.returnedQuantity());
            item.put("allocatedAmount", line.allocatedAmount());
            items.add(item);
        }
        payload.put("items", items);
        return payload;
    }

    /** The common publisher bean exists only when the relay is enabled; rows are always written so none are lost. */
    private OutboxPublisher publisher() {
        OutboxPublisher shared = outbox.getIfAvailable();
        return shared != null ? shared : new OutboxPublisher(jdbcTemplate.getObject(), objectMapper.getObject());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<RefundView> find(UUID tenantId, UUID refundId) {
        return jdbc.sql("SELECT " + REFUND_COLUMNS + " FROM refunds WHERE tenant_id = :tenant AND refund_id = :refund")
                .param("tenant", tenantId).param("refund", refundId).query(JdbcRefundStore::refund).optional()
                .map(this::withItems);
    }

    @Override
    @Transactional(readOnly = true)
    public Refunds.Page succeededSince(Instant since, int page, int size) {
        OffsetDateTime from = OffsetDateTime.ofInstant(since, ZoneOffset.UTC);
        long total = jdbc.sql("SELECT count(*) FROM refunds WHERE status = 'SUCCEEDED' AND refunded_at >= :since")
                .param("since", from).query(Long.class).single();
        List<RefundView> items = jdbc.sql("SELECT " + REFUND_COLUMNS + """
                FROM refunds WHERE status = 'SUCCEEDED' AND refunded_at >= :since
                ORDER BY refunded_at, refund_id LIMIT :limit OFFSET :offset
                """).param("since", from).param("limit", size).param("offset", (long) page * size)
                .query(JdbcRefundStore::refund).list().stream().map(this::withItems).toList();
        return new Refunds.Page(items, page, (int) ((total + size - 1) / size));
    }

    private RefundView withItems(RefundView refund) {
        List<RefundView.Item> items = jdbc.sql("""
                SELECT refund_item_id, order_item_id, return_item_id, product_id, returned_quantity, allocated_amount
                FROM refund_items WHERE tenant_id = :tenant AND refund_id = :refund ORDER BY created_at, refund_item_id
                """).param("tenant", refund.tenantId()).param("refund", refund.refundId())
                .query((row, i) -> new RefundView.Item(row.getObject("refund_item_id", UUID.class),
                        row.getObject("order_item_id", UUID.class), row.getObject("return_item_id", UUID.class),
                        row.getObject("product_id", UUID.class), row.getBigDecimal("returned_quantity"),
                        row.getBigDecimal("allocated_amount")))
                .list();
        return new RefundView(refund.refundId(), refund.tenantId(), refund.paymentId(), refund.orderId(),
                refund.returnId(), refund.status(), refund.amount(), refund.currency(), refund.reason(),
                refund.providerName(), refund.providerRefundId(), refund.allocationStatus(), refund.requestedBy(),
                refund.refundedAt(), refund.createdAt(), items, refund.refundMethod());
    }

    private static RefundView refund(ResultSet row, int index) throws SQLException {
        return new RefundView(row.getObject("refund_id", UUID.class), row.getObject("tenant_id", UUID.class),
                row.getObject("payment_id", UUID.class), row.getObject("order_id", UUID.class),
                row.getObject("return_id", UUID.class), row.getString("status"), row.getBigDecimal("amount"),
                row.getString("currency").trim(), row.getString("reason"), row.getString("provider_name"),
                row.getString("provider_refund_id"), row.getString("allocation_status"),
                row.getObject("requested_by", UUID.class), instant(row, "refunded_at"), instant(row, "created_at"),
                List.of(), row.getString("refund_method"));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record Payment(UUID orderId, String status, BigDecimal amount, String currency, String providerName,
                           boolean collected, BigDecimal refunded, BigDecimal reserved) {
    }

    record Fingerprint(UUID paymentId, UUID orderId, UUID returnId, String amount, String currency, String reason,
                       List<Line> lines, String refundMethod) {
    }

    record Created(UUID refundId) {
    }
}
