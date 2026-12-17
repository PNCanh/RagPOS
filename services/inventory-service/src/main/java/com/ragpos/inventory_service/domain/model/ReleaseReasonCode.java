package com.ragpos.inventory_service.domain.model;

import java.util.Map;

public enum ReleaseReasonCode {
	CUSTOMER_CHANGED_MIND,
	EDIT_ORDER_ITEMS,
	CANNOT_PAY,
	CASHIER_MISTAKE,
	OTHER,
	EXPIRED,
	SYSTEM_ERROR,
	PRICE_CHANGED_CONCURRENTLY;

	public static ReleaseReasonCode fromOrderRequest(String raw) {
		if (raw == null || raw.isBlank()) {
			throw InventoryException.badRequest(
					"INVALID_RELEASE_REASON_CODE", "Mã lý do giải phóng giữ chỗ không được để trống.",
					Map.of("reasonCode", "reasonCode là bắt buộc."));
		}
		try {
			return ReleaseReasonCode.valueOf(raw.trim().toUpperCase());
		} catch (IllegalArgumentException ex) {
			throw InventoryException.badRequest(
					"INVALID_RELEASE_REASON_CODE", "Mã lý do giải phóng giữ chỗ không hợp lệ.",
					Map.of("reasonCode", "Giá trị reasonCode không hợp lệ."));
		}
	}
}
