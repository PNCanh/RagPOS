package com.ragpos.inventory_service.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One physical count of one product (stock_counts): evidence that is never updated, only superseded by a new count. */
@Entity
@Table(name = "stock_counts")
public class StockCountEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "count_id", nullable = false, updatable = false)
    private UUID countId;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    @Column(name = "count_session_id", nullable = false, updatable = false)
    private UUID countSessionId;

    @Column(name = "counted_at", nullable = false, updatable = false)
    private Instant countedAt;

    @Column(name = "cutoff_version", nullable = false, updatable = false)
    private long cutoffVersion;

    @Column(name = "system_quantity", nullable = false, updatable = false, precision = 18, scale = 3)
    private BigDecimal systemQuantity;

    @Column(name = "actual_quantity", nullable = false, updatable = false, precision = 18, scale = 3)
    private BigDecimal actualQuantity;

    @Generated(event = EventType.INSERT)
    @Column(name = "delta_quantity", insertable = false, updatable = false, precision = 18, scale = 3)
    private BigDecimal deltaQuantity;

    @Column(name = "counted_by", nullable = false, updatable = false)
    private UUID countedBy;

    @Column(name = "note", columnDefinition = "text", updatable = false)
    private String note;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public UUID getCountId() {
        return countId;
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

    public UUID getCountSessionId() {
        return countSessionId;
    }

    public void setCountSessionId(UUID countSessionId) {
        this.countSessionId = countSessionId;
    }

    public Instant getCountedAt() {
        return countedAt;
    }

    public void setCountedAt(Instant countedAt) {
        this.countedAt = countedAt;
    }

    public long getCutoffVersion() {
        return cutoffVersion;
    }

    public void setCutoffVersion(long cutoffVersion) {
        this.cutoffVersion = cutoffVersion;
    }

    public BigDecimal getSystemQuantity() {
        return systemQuantity;
    }

    public void setSystemQuantity(BigDecimal systemQuantity) {
        this.systemQuantity = systemQuantity;
    }

    public BigDecimal getActualQuantity() {
        return actualQuantity;
    }

    public void setActualQuantity(BigDecimal actualQuantity) {
        this.actualQuantity = actualQuantity;
    }

    /** Database-generated actual − system; computed locally until the row is flushed. */
    public BigDecimal getDeltaQuantity() {
        return deltaQuantity != null ? deltaQuantity : actualQuantity.subtract(systemQuantity);
    }

    public UUID getCountedBy() {
        return countedBy;
    }

    public void setCountedBy(UUID countedBy) {
        this.countedBy = countedBy;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
