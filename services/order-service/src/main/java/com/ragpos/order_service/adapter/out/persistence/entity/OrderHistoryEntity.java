package com.ragpos.order_service.adapter.out.persistence.entity;

import com.ragpos.order_service.domain.model.OrderStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Append-only audit row (BR-POS02); the database trigger rejects updates and deletes. */
@Entity
@Immutable
@Table(name = "order_history")
public class OrderHistoryEntity {

    @Id
    @Column(name = "history_id", nullable = false, updatable = false)
    private UUID historyId;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "action", nullable = false, length = 50)
    private String action;

    @Enumerated(EnumType.STRING)
    @Column(name = "old_status", length = 30)
    private OrderStatus oldStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "new_status", nullable = false, length = 30)
    private OrderStatus newStatus;

    @Column(name = "actor_user_id")
    private UUID actorUserId;

    @Column(name = "source_service", length = 50)
    private String sourceService;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "details", columnDefinition = "jsonb")
    private Map<String, Object> details;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    public static OrderHistoryEntity of(OrderEntity order, String action, OrderStatus oldStatus, UUID actor, Map<String, Object> details) {
        OrderHistoryEntity h = new OrderHistoryEntity();
        h.historyId = UUID.randomUUID();
        h.tenantId = order.getTenantId();
        h.orderId = order.getOrderId();
        h.action = action;
        h.oldStatus = oldStatus;
        h.newStatus = order.getStatus();
        h.actorUserId = actor;
        h.sourceService = "order-service";
        h.details = details;
        h.occurredAt = Instant.now();
        return h;
    }

    public UUID getHistoryId() {
        return historyId;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public String getAction() {
        return action;
    }

    public OrderStatus getOldStatus() {
        return oldStatus;
    }

    public OrderStatus getNewStatus() {
        return newStatus;
    }

    public UUID getActorUserId() {
        return actorUserId;
    }

    public String getSourceService() {
        return sourceService;
    }

    public Map<String, Object> getDetails() {
        return details;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
