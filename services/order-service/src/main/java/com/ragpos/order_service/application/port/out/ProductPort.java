package com.ragpos.order_service.application.port.out;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Product Service lookup (FR-POS02): current price, unit and sale status for the given ids. */
public interface ProductPort {

    record ProductSnapshot(UUID productId, String sku, String productName, String unitCode, int quantityScale,
                           BigDecimal sellingPrice, String currency, String status) {
        public boolean isSellable() {
            return "ACTIVE".equals(status);
        }
    }

    List<ProductSnapshot> findByIds(UUID tenantId, UUID actorUserId, List<UUID> productIds);
}
