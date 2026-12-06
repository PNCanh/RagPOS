package com.ragpos.payment_service.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Allocation of a refund to sold lines, supplied by Sales when the return is approved. */
@Entity
@Immutable
@Table(name = "refund_items")
public class RefundItemEntity {

    @Id
    @Column(name = "refund_item_id", nullable = false, updatable = false)
    private UUID refundItemId;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "refund_id", nullable = false)
    private UUID refundId;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "order_item_id", nullable = false)
    private UUID orderItemId;

    @Column(name = "return_item_id")
    private UUID returnItemId;

    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Column(name = "returned_quantity", nullable = false, precision = 18, scale = 3)
    private BigDecimal returnedQuantity;

    @Column(name = "allocated_amount", nullable = false, precision = 18, scale = 2)
    private BigDecimal allocatedAmount;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public static RefundItemEntity of(RefundEntity refund, UUID orderItemId, UUID returnItemId, UUID productId,
                                      BigDecimal returnedQuantity, BigDecimal allocatedAmount) {
        RefundItemEntity item = new RefundItemEntity();
        item.refundItemId = UUID.randomUUID();
        item.tenantId = refund.getTenantId();
        item.refundId = refund.getRefundId();
        item.orderId = refund.getOrderId();
        item.orderItemId = orderItemId;
        item.returnItemId = returnItemId;
        item.productId = productId;
        item.returnedQuantity = returnedQuantity;
        item.allocatedAmount = allocatedAmount;
        return item;
    }

    public UUID getRefundItemId() {
        return refundItemId;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public UUID getRefundId() {
        return refundId;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public UUID getOrderItemId() {
        return orderItemId;
    }

    public UUID getReturnItemId() {
        return returnItemId;
    }

    public UUID getProductId() {
        return productId;
    }

    public BigDecimal getReturnedQuantity() {
        return returnedQuantity;
    }

    public BigDecimal getAllocatedAmount() {
        return allocatedAmount;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
