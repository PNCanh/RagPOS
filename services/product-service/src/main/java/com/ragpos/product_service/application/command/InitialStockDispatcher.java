package com.ragpos.product_service.application.command;

import com.ragpos.product_service.application.port.out.ProductStore.ProductView;
import java.util.UUID;

/**
 * Decouples CreateProduct from Task 6 initial stock dispatch so HTTP calls
 * always run strictly outside the local product creation transaction.
 */
public interface InitialStockDispatcher {

	ProductView tryDispatchAfterCreate(UUID tenantId, UUID productId);
}
