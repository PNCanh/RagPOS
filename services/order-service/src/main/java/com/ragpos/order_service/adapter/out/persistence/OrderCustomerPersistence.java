package com.ragpos.order_service.adapter.out.persistence;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.LinkOrderCustomer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class OrderCustomerPersistence implements LinkOrderCustomer.Store {

    private final JdbcClient jdbc;

    OrderCustomerPersistence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void set(UUID tenantId, UUID actorId, UUID orderId, UUID customerId) {
        Row row = jdbc.sql("""
                SELECT status, customer_id FROM orders
                WHERE tenant_id = :tenant AND order_id = :order AND created_by = :actor FOR UPDATE
                """).param("tenant", tenantId).param("order", orderId).param("actor", actorId)
                .query((rs, index) -> new Row(rs.getString("status"), rs.getObject("customer_id", UUID.class)))
                .optional().orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Order not found."));
        if (!"DRAFT".equals(row.status())) {
            throw DomainException.conflict("ORDER_NOT_DRAFT", "Only a draft order can change its customer.");
        }
        boolean reserving = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests
                    WHERE tenant_id = :tenant AND operation_type = 'RESERVE_ORDER'
                      AND request_key = :key AND status = 'PROCESSING')
                """).param("tenant", tenantId).param("key", orderId.toString()).query(Boolean.class).single();
        if (reserving) {
            throw DomainException.conflict("ORDER_RESERVING", "Order reservation needs reconciliation.");
        }
        if (Objects.equals(row.customerId(), customerId)) {
            return;
        }
        jdbc.sql("""
                UPDATE orders SET customer_id = CAST(:customer AS uuid), updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND order_id = :order
                """).param("customer", customerId == null ? null : customerId.toString(), java.sql.Types.VARCHAR)
                .param("tenant", tenantId).param("order", orderId).update();
        jdbc.sql("""
                INSERT INTO order_history (history_id, tenant_id, order_id, action, old_status, new_status,
                    actor_user_id, details, occurred_at)
                VALUES (:id, :tenant, :order, 'CUSTOMER_SET', 'DRAFT', 'DRAFT', :actor,
                    jsonb_build_object('customer_id', CAST(:customer AS uuid),
                        'previous_customer_id', CAST(:previous AS uuid)),
                    CURRENT_TIMESTAMP)
                """).param("id", UUID.randomUUID()).param("tenant", tenantId).param("order", orderId)
                .param("actor", actorId)
                .param("customer", customerId == null ? null : customerId.toString(), java.sql.Types.VARCHAR)
                .param("previous", row.customerId() == null ? null : row.customerId().toString(),
                        java.sql.Types.VARCHAR)
                .update();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Optional<UUID>> find(UUID tenantId, UUID actorId, boolean canReadAll, UUID orderId) {
        return jdbc.sql("""
                SELECT customer_id FROM orders
                WHERE tenant_id = :tenant AND order_id = :order AND (:all OR created_by = :actor)
                """).param("tenant", tenantId).param("order", orderId).param("actor", actorId)
                .param("all", canReadAll)
                .query((rs, index) -> Optional.ofNullable(rs.getObject("customer_id", UUID.class))).optional();
    }

    private record Row(String status, UUID customerId) {
    }
}
