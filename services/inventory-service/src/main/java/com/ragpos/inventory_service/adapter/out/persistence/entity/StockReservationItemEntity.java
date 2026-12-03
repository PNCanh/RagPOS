package com.ragpos.inventory_service.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One product line of a hold (stock_reservation_items); one row per product and per order item. */
@Entity
@Immutable
@Table(name = "stock_reservation_items")
public class StockReservationItemEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "reservation_item_id", nullable = false, updatable = false)
    private UUID reservationItemId;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "reservation_id", nullable = false)
    private UUID reservationId;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "order_item_id", nullable = false)
    private UUID orderItemId;

    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Column(name = "quantity", nullable = false, precision = 18, scale = 3)
    private BigDecimal quantity;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public static StockReservationItemEntity of(StockReservationEntity reservation, UUID orderItemId, UUID productId, BigDecimal quantity) {
        StockReservationItemEntity item = new StockReservationItemEntity();
        item.tenantId = reservation.getTenantId();
        item.reservationId = reservation.getReservationId();
        item.orderId = reservation.getOrderId();
        item.orderItemId = orderItemId;
        item.productId = productId;
        item.quantity = quantity;
        return item;
    }

    public UUID getReservationItemId() {
        return reservationItemId;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public UUID getReservationId() {
        return reservationId;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public UUID getOrderItemId() {
        return orderItemId;
    }

    public UUID getProductId() {
        return productId;
    }

    public BigDecimal getQuantity() {
        return quantity;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
