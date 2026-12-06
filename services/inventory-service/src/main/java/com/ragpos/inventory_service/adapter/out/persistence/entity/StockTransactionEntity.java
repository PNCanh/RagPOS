package com.ragpos.inventory_service.adapter.out.persistence.entity;

import com.ragpos.inventory_service.domain.model.MovementType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Immutable S ledger row (stock_transactions). */
@Entity
@Immutable
@Table(name = "stock_transactions")
public class StockTransactionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "transaction_id", nullable = false, updatable = false)
    private UUID transactionId;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Enumerated(EnumType.STRING)
    @Column(name = "movement_type", nullable = false, length = 20)
    private MovementType movementType;

    @Column(name = "quantity_delta", nullable = false, precision = 18, scale = 3)
    private BigDecimal quantityDelta;

    @Column(name = "on_hand_before", nullable = false, precision = 18, scale = 3)
    private BigDecimal onHandBefore;

    @Column(name = "on_hand_after", nullable = false, precision = 18, scale = 3)
    private BigDecimal onHandAfter;

    @Column(name = "reserved_before", nullable = false, precision = 18, scale = 3)
    private BigDecimal reservedBefore;

    @Column(name = "reserved_after", nullable = false, precision = 18, scale = 3)
    private BigDecimal reservedAfter;

    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "order_item_id")
    private UUID orderItemId;

    @Column(name = "reservation_id")
    private UUID reservationId;

    @Column(name = "adjustment_id")
    private UUID adjustmentId;

    @Column(name = "receipt_item_id")
    private UUID receiptItemId;

    @Column(name = "operation_id", nullable = false)
    private UUID operationId;

    @Column(name = "actor_user_id")
    private UUID actorUserId;

    @Column(name = "source_service", length = 50)
    private String sourceService;

    @Column(name = "reason", nullable = false, columnDefinition = "text")
    private String reason;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    public UUID getTransactionId() {
        return transactionId;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public void setTenantId(UUID tenantId) {
        this.tenantId = tenantId;
    }

    public UUID getProductId() {
        return productId;
    }

    public void setProductId(UUID productId) {
        this.productId = productId;
    }

    public MovementType getMovementType() {
        return movementType;
    }

    public void setMovementType(MovementType movementType) {
        this.movementType = movementType;
    }

    public BigDecimal getQuantityDelta() {
        return quantityDelta;
    }

    public void setQuantityDelta(BigDecimal quantityDelta) {
        this.quantityDelta = quantityDelta;
    }

    public BigDecimal getOnHandBefore() {
        return onHandBefore;
    }

    public void setOnHandBefore(BigDecimal onHandBefore) {
        this.onHandBefore = onHandBefore;
    }

    public BigDecimal getOnHandAfter() {
        return onHandAfter;
    }

    public void setOnHandAfter(BigDecimal onHandAfter) {
        this.onHandAfter = onHandAfter;
    }

    public BigDecimal getReservedBefore() {
        return reservedBefore;
    }

    public void setReservedBefore(BigDecimal reservedBefore) {
        this.reservedBefore = reservedBefore;
    }

    public BigDecimal getReservedAfter() {
        return reservedAfter;
    }

    public void setReservedAfter(BigDecimal reservedAfter) {
        this.reservedAfter = reservedAfter;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public void setOrderId(UUID orderId) {
        this.orderId = orderId;
    }

    public UUID getOrderItemId() {
        return orderItemId;
    }

    public void setOrderItemId(UUID orderItemId) {
        this.orderItemId = orderItemId;
    }

    public UUID getReservationId() {
        return reservationId;
    }

    public void setReservationId(UUID reservationId) {
        this.reservationId = reservationId;
    }

    public UUID getAdjustmentId() {
        return adjustmentId;
    }

    public void setAdjustmentId(UUID adjustmentId) {
        this.adjustmentId = adjustmentId;
    }

    public UUID getReceiptItemId() {
        return receiptItemId;
    }

    public void setReceiptItemId(UUID receiptItemId) {
        this.receiptItemId = receiptItemId;
    }

    public UUID getOperationId() {
        return operationId;
    }

    public void setOperationId(UUID operationId) {
        this.operationId = operationId;
    }

    public UUID getActorUserId() {
        return actorUserId;
    }

    public void setActorUserId(UUID actorUserId) {
        this.actorUserId = actorUserId;
    }

    public String getSourceService() {
        return sourceService;
    }

    public void setSourceService(String sourceService) {
        this.sourceService = sourceService;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(Instant occurredAt) {
        this.occurredAt = occurredAt;
    }
}
