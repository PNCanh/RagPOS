package com.ragpos.order_service.adapter.out.persistence;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.order_service.application.command.CreateDraftOrder.RequestConflict;
import com.ragpos.order_service.application.command.CreateDraftOrder.Result;
import com.ragpos.order_service.application.command.CreateDraftOrder.Store;
import com.ragpos.order_service.application.query.FindOrder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class DraftOrderPersistence implements Store, FindOrder.Store {

    private final JdbcClient jdbc;

    DraftOrderPersistence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<FindOrder.Result> find(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId) {
        return jdbc.sql("""
                SELECT order_id, order_number, created_by, created_at, status, gross_amount, discount_amount,
                       total_amount, currency, updated_at, cancelled_at, cancellation_reason,
                       order_discount_type, order_discount_value,
                       (SELECT COALESCE(SUM(i.order_discount_share), 0) FROM order_items i
                        WHERE i.tenant_id = o.tenant_id AND i.order_id = o.order_id) AS order_discount_amount
                FROM orders o
                WHERE tenant_id = :tenantId AND order_id = :orderId
                  AND (:canReadAll OR created_by = :actorUserId)
                """)
                .param("tenantId", tenantId)
                .param("orderId", orderId)
                .param("actorUserId", actorUserId)
                .param("canReadAll", canReadAll)
                .query((row, rowNumber) -> new FindOrder.Result(row.getObject("order_id", UUID.class),
                        row.getString("order_number"), row.getObject("created_by", UUID.class),
                        row.getObject("created_at", OffsetDateTime.class).toInstant(),
                        row.getString("status"), row.getBigDecimal("gross_amount"), row.getBigDecimal("discount_amount"),
                        row.getBigDecimal("total_amount"), row.getString("currency"),
                        findItems(tenantId, orderId), row.getObject("updated_at", OffsetDateTime.class).toInstant(),
                        Optional.ofNullable(row.getObject("cancelled_at", OffsetDateTime.class))
                                .map(OffsetDateTime::toInstant).orElse(null),
                        row.getString("cancellation_reason"),
                        row.getBigDecimal("discount_amount").subtract(row.getBigDecimal("order_discount_amount")),
                        row.getString("order_discount_type"), row.getBigDecimal("order_discount_value"),
                        row.getBigDecimal("order_discount_amount")))
                .optional();
    }

    @Override
    public List<FindOrder.Summary> list(
            UUID tenantId, UUID actorUserId, boolean canReadAll, FindOrder.Filters filters) {
        return jdbc.sql("""
                SELECT order_id, order_number, created_by, created_at, status, total_amount, currency,
                       updated_at, gross_amount, discount_amount
                FROM orders
                WHERE tenant_id = :tenantId AND (:canReadAll OR created_by = :actorUserId)
                  AND (CAST(:orderNumber AS text) IS NULL OR starts_with(lower(order_number), lower(:orderNumber)))
                  AND (CAST(:status AS text) IS NULL OR status = :status)
                  AND (CAST(:createdFrom AS timestamptz) IS NULL OR created_at >= :createdFrom)
                  AND (CAST(:createdTo AS timestamptz) IS NULL OR created_at < :createdTo)
                ORDER BY created_at DESC, order_id DESC
                LIMIT :limit OFFSET :offset
                """)
                .param("tenantId", tenantId)
                .param("actorUserId", actorUserId)
                .param("canReadAll", canReadAll)
                .param("orderNumber", filters.orderNumber())
                .param("status", filters.status() == null ? null : filters.status().name())
                .param("createdFrom", filters.createdFrom() == null ? null : filters.createdFrom().atOffset(ZoneOffset.UTC))
                .param("createdTo", filters.createdTo() == null ? null : filters.createdTo().atOffset(ZoneOffset.UTC))
                .param("limit", filters.size() + 1)
                .param("offset", (long) filters.page() * filters.size())
                .query((row, index) -> new FindOrder.Summary(row.getObject("order_id", UUID.class),
                        row.getString("order_number"), row.getObject("created_by", UUID.class),
                        row.getObject("created_at", OffsetDateTime.class).toInstant(), row.getString("status"),
                        row.getBigDecimal("total_amount"), row.getString("currency"),
                        row.getObject("updated_at", OffsetDateTime.class).toInstant(),
                        row.getBigDecimal("gross_amount"), row.getBigDecimal("discount_amount")))
                .list();
    }

    private List<FindOrder.Item> findItems(UUID tenantId, UUID orderId) {
        return jdbc.sql("""
                SELECT order_item_id, product_id, sku_snapshot, product_name_snapshot, unit_snapshot, quantity, unit_price,
                       gross_line_amount, line_discount_amount, line_total_amount, order_discount_share FROM order_items
                WHERE tenant_id = :tenantId AND order_id = :orderId
                ORDER BY created_at, order_item_id
                """)
                .param("tenantId", tenantId)
                .param("orderId", orderId)
                .query((row, index) -> new FindOrder.Item(row.getObject("order_item_id", UUID.class),
                        row.getObject("product_id", UUID.class),
                        row.getString("sku_snapshot"), row.getString("product_name_snapshot"),
                        row.getString("unit_snapshot"), row.getBigDecimal("quantity"),
                        row.getBigDecimal("unit_price"), row.getBigDecimal("gross_line_amount"),
                        row.getBigDecimal("line_discount_amount"), row.getBigDecimal("line_total_amount"),
                        row.getBigDecimal("order_discount_share")))
                .list();
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<FindOrder.Receipt> receipt(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId) {
        return jdbc.sql("""
                SELECT order_id, order_number, completed_at, payment_id, gross_amount, discount_amount,
                       total_amount, currency, (SELECT (r.result_data ->> 'cash_received')::numeric
                           FROM operation_requests r
                           WHERE r.tenant_id = o.tenant_id AND r.operation_type = 'CASH_CHECKOUT'
                             AND r.request_key = CAST(o.order_id AS text) AND r.status = 'SUCCEEDED') AS cash_received
                FROM orders o
                WHERE o.tenant_id = :tenantId AND o.order_id = :orderId
                  AND (:canReadAll OR o.created_by = :actorUserId)
                  AND o.status IN ('COMPLETED', 'RETURN_PROCESSING', 'PARTIALLY_RETURNED', 'RETURNED')
                """).param("tenantId", tenantId).param("orderId", orderId)
                .param("actorUserId", actorUserId).param("canReadAll", canReadAll)
                .query((row, index) -> {
                    var total = row.getBigDecimal("total_amount");
                    var received = row.getBigDecimal("cash_received");
                    return new FindOrder.Receipt(row.getObject("order_id", UUID.class), row.getString("order_number"),
                            row.getObject("completed_at", OffsetDateTime.class).toInstant(),
                            row.getObject("payment_id", UUID.class), row.getBigDecimal("gross_amount"),
                            row.getBigDecimal("discount_amount"), total, row.getString("currency"),
                            findItems(tenantId, orderId), received, received == null ? null : received.subtract(total));
                })
                .optional();
    }

    @Override
    public Optional<List<FindOrder.HistoryEntry>> history(
            UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId) {
        List<FindOrder.HistoryEntry> history = jdbc.sql("""
                SELECT h.action, h.old_status, h.new_status, h.actor_user_id, h.occurred_at
                FROM orders o LEFT JOIN order_history h ON h.tenant_id = o.tenant_id AND h.order_id = o.order_id
                WHERE o.tenant_id = :tenantId AND o.order_id = :orderId
                  AND (:canReadAll OR o.created_by = :actorUserId)
                ORDER BY h.occurred_at, h.history_id
                """)
                .param("tenantId", tenantId)
                .param("orderId", orderId)
                .param("actorUserId", actorUserId)
                .param("canReadAll", canReadAll)
                .query((row, index) -> {
                    var occurredAt = row.getObject("occurred_at", OffsetDateTime.class);
                    return new FindOrder.HistoryEntry(row.getString("action"), row.getString("old_status"),
                            row.getString("new_status"), row.getObject("actor_user_id", UUID.class),
                            occurredAt == null ? null : occurredAt.toInstant());
                }).list();
        if (history.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(history.getFirst().action() == null ? List.of() : history);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result create(UUID tenantId, UUID actorUserId, String requestKey, String requestHash) {
        int claimed = jdbc.sql("""
                INSERT INTO operation_requests
                    (tenant_id, operation_type, request_key, request_hash, actor_user_id, status)
                VALUES (:tenantId, 'CREATE_ORDER', :requestKey, :requestHash, :actorUserId, 'PROCESSING')
                ON CONFLICT (tenant_id, operation_type, request_key) DO NOTHING
                """)
                .param("tenantId", tenantId)
                .param("requestKey", requestKey)
                .param("requestHash", requestHash)
                .param("actorUserId", actorUserId)
                .update();

        UUID orderId;
        if (claimed == 0) {
            orderId = findPreviousOrder(tenantId, requestKey, requestHash);
        } else {
            orderId = UUID.randomUUID();
            insertDraft(tenantId, actorUserId, orderId);
            int updated = jdbc.sql("""
                    UPDATE operation_requests
                    SET status = 'SUCCEEDED', result_data = jsonb_build_object('order_id', CAST(:orderId AS uuid)),
                        updated_at = CURRENT_TIMESTAMP
                    WHERE tenant_id = :tenantId AND operation_type = 'CREATE_ORDER'
                      AND request_key = :requestKey AND status = 'PROCESSING'
                    """)
                    .param("orderId", orderId)
                    .param("tenantId", tenantId)
                    .param("requestKey", requestKey)
                    .update();
            if (updated != 1) {
                throw new IllegalStateException("Could not record the result of draft order creation");
            }
        }

        return jdbc.sql("""
                SELECT order_id, order_number, created_by, created_at
                FROM orders WHERE tenant_id = :tenantId AND order_id = :orderId
                """)
                .param("tenantId", tenantId)
                .param("orderId", orderId)
                .query((row, rowNumber) -> new Result(row.getObject("order_id", UUID.class),
                        row.getString("order_number"), row.getObject("created_by", UUID.class),
                        row.getObject("created_at", OffsetDateTime.class).toInstant()))
                .single();
    }

    private UUID findPreviousOrder(UUID tenantId, String requestKey, String requestHash) {
        return jdbc.sql("""
                SELECT request_hash, status, result_data ->> 'order_id' AS order_id
                FROM operation_requests
                WHERE tenant_id = :tenantId AND operation_type = 'CREATE_ORDER' AND request_key = :requestKey
                """)
                .param("tenantId", tenantId)
                .param("requestKey", requestKey)
                .query((row, rowNumber) -> {
                    if (!requestHash.equals(row.getString("request_hash"))) {
                        throw new RequestConflict();
                    }
                    String orderId = row.getString("order_id");
                    if (!"SUCCEEDED".equals(row.getString("status")) || orderId == null) {
                        throw new IllegalStateException("The previous draft order request has no recorded result");
                    }
                    return UUID.fromString(orderId);
                })
                .single();
    }

    private void insertDraft(UUID tenantId, UUID actorUserId, UUID orderId) {
        jdbc.sql("""
                INSERT INTO orders
                    (order_id, tenant_id, order_number, created_by, status, gross_amount, discount_amount, currency)
                VALUES (:orderId, :tenantId, :orderNumber, :actorUserId, 'DRAFT', 0, 0, 'VND')
                """)
                .param("orderId", orderId)
                .param("tenantId", tenantId)
                .param("orderNumber", "POS-" + orderId)
                .param("actorUserId", actorUserId)
                .update();

        jdbc.sql("""
                INSERT INTO order_history
                    (history_id, tenant_id, order_id, action, new_status, actor_user_id, occurred_at)
                VALUES (:historyId, :tenantId, :orderId, 'CREATE_ORDER', 'DRAFT', :actorUserId, CURRENT_TIMESTAMP)
                """)
                .param("historyId", UUID.randomUUID())
                .param("tenantId", tenantId)
                .param("orderId", orderId)
                .param("actorUserId", actorUserId)
                .update();
    }
}
