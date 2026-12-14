package com.ragpos.product_service.application.policy;

import com.ragpos.product_service.domain.model.InitialStockIntentType;
import org.springframework.stereotype.Component;

/**
 * Isolated authorization policy for RETRY_INITIAL_STOCK (V2-06, V3-03).
 * Provisional pending XN-AUTH-06 confirmation for ZERO_BALANCE_INIT.
 */
@Component
public class RetryInitialStockPermissionPolicy {

	public static final String PRODUCT_MANAGE = "product.manage";
	public static final String INVENTORY_STOCK_IN = "inventory.stock_in";

	public String requiredPermission(InitialStockIntentType intentType) {
		return switch (intentType) {
			// Provisional proposal pending XN-AUTH-06 confirmation
			case ZERO_BALANCE_INIT -> PRODUCT_MANAGE;
			case POSITIVE_INITIAL_STOCK -> INVENTORY_STOCK_IN;
		};
	}
}
