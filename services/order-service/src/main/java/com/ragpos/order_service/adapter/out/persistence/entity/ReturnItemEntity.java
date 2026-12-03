package com.ragpos.order_service.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One sold line inside a return request: what was asked, approved, refunded and received back. */
@Entity
@Table(name = "return_items")
public class ReturnItemEntity {

    @Id
    @Column(name = "return_item_id", nullable = false, updatable = false)
    private UUID returnItemId;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "return_id", nullable = false, updatable = false)
    private UUID returnId;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "order_item_id", nullable = false, updatable = false)
    private UUID orderItemId;

    @Column(name = "requested_quantity", nullable = false, precision = 18, scale = 3)
    private BigDecimal requestedQuantity;

    @Column(name = "approved_quantity", nullable = false, precision = 18, scale = 3)
    private BigDecimal approvedQuantity = BigDecimal.ZERO;

    @Column(name = "approved_refund_amount", nullable = false, precision = 18, scale = 2)
    private BigDecimal approvedRefundAmount = BigDecimal.ZERO;

    @Column(name = "received_quantity", nullable = false, precision = 18, scale = 3)
    private BigDecimal receivedQuantity = BigDecimal.ZERO;

    @Column(name = "refunded_quantity", nullable = false, precision = 18, scale = 3)
    private BigDecimal refundedQuantity = BigDecimal.ZERO;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static ReturnItemEntity of(ReturnRequestEntity request, UUID orderItemId, BigDecimal requestedQuantity) {
        ReturnItemEntity item = new ReturnItemEntity();
        item.returnItemId = UUID.randomUUID();
        item.tenantId = request.getTenantId();
        item.returnId = request.getReturnId();
        item.orderId = request.getOrderId();
        item.orderItemId = orderItemId;
        item.requestedQuantity = requestedQuantity;
        return item;
    }

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getReturnItemId() {
        return returnItemId;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public UUID getReturnId() {
        return returnId;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public UUID getOrderItemId() {
        return orderItemId;
    }

    public BigDecimal getRequestedQuantity() {
        return requestedQuantity;
    }

    public BigDecimal getApprovedQuantity() {
        return approvedQuantity;
    }

    public void setApprovedQuantity(BigDecimal approvedQuantity) {
        this.approvedQuantity = approvedQuantity;
    }

    public BigDecimal getApprovedRefundAmount() {
        return approvedRefundAmount;
    }

    public void setApprovedRefundAmount(BigDecimal approvedRefundAmount) {
        this.approvedRefundAmount = approvedRefundAmount;
    }

    public BigDecimal getReceivedQuantity() {
        return receivedQuantity;
    }

    public void setReceivedQuantity(BigDecimal receivedQuantity) {
        this.receivedQuantity = receivedQuantity;
    }

    public BigDecimal getRefundedQuantity() {
        return refundedQuantity;
    }

    public void setRefundedQuantity(BigDecimal refundedQuantity) {
        this.refundedQuantity = refundedQuantity;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
