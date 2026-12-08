package com.ragpos.order_service.adapter.out.persistence;

import java.time.OffsetDateTime;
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
    public Optional<FindOrder.Result> find(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId) {
        return jdbc.sql("""
                SELECT order_id, order_number, created_by, created_at, status, total_amount, currency
                FROM orders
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
                        row.getString("status"), row.getBigDecimal("total_amount"), row.getString("currency")))
                .optional();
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
