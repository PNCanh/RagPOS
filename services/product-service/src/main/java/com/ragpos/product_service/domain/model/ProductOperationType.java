package com.ragpos.product_service.domain.model;

import java.util.Locale;

/**
 * Canonical 6 operation types owned by Product Service (Roadmap §1.6, V3-03).
 */
public enum ProductOperationType {
	CREATE_PRODUCT,
	UPDATE_PRODUCT,
	CHANGE_PRODUCT_STATUS,
	CREATE_CATEGORY,
	UPDATE_CATEGORY,
	RETRY_INITIAL_STOCK;

	public static ProductOperationType fromCode(String raw) {
		if (raw == null || raw.isBlank()) {
			throw ProductException.badRequest("INVALID_OPERATION_TYPE", "Loại thao tác không hợp lệ.");
		}
		try {
			return ProductOperationType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException ex) {
			throw ProductException.badRequest(
					"INVALID_OPERATION_TYPE", "Loại thao tác không thuộc danh mục Product Service.");
		}
	}
}
