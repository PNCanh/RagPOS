package com.ragpos.product_service.application.policy;

import com.ragpos.product_service.domain.model.InitialStockIntentType;
import org.springframework.stereotype.Component;

/**
 * Approved authorization policy for RETRY_INITIAL_STOCK (XN-AUTH-06).
 * ZERO_BALANCE_INIT -> product.manage; POSITIVE_INITIAL_STOCK -> inventory.stock_in.
 */
@Component
public class RetryInitialStockPermissionPolicy {

	public static final String PRODUCT_MANAGE = "product.manage";
	public static final String INVENTORY_STOCK_IN = "inventory.stock_in";

	public String requiredPermission(InitialStockIntentType intentType) {
		return switch (intentType) {
			case ZERO_BALANCE_INIT -> PRODUCT_MANAGE;
			case POSITIVE_INITIAL_STOCK -> INVENTORY_STOCK_IN;
		};
	}
}
