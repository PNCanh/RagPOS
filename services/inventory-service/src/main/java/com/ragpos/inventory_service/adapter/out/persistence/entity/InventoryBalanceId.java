package com.ragpos.inventory_service.adapter.out.persistence.entity;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/** Composite key of inventory_balances: one row per product per tenant. */
public class InventoryBalanceId implements Serializable {

    private UUID tenantId;
    private UUID productId;

    public InventoryBalanceId() {
    }

    public InventoryBalanceId(UUID tenantId, UUID productId) {
        this.tenantId = tenantId;
        this.productId = productId;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public UUID getProductId() {
        return productId;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof InventoryBalanceId other
                && Objects.equals(tenantId, other.tenantId)
                && Objects.equals(productId, other.productId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, productId);
    }
}
