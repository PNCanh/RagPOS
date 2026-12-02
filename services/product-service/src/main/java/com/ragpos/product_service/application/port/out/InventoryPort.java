package com.ragpos.product_service.application.port.out;

import java.util.UUID;

public interface InventoryPort {
    void initializeBalance(UUID tenantId, UUID actorUserId, UUID productId, String unitCode, int quantityScale);
}
