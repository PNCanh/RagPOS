package com.ragpos.inventory_service.domain.model;

import java.util.Map;

public enum StockInReason {
	NEW_PURCHASE,
	REPLENISHMENT,
	GIFT_RECEIVED,
	OTHER;

	public static StockInReason parseForManualVoucher(String raw) {
		if (raw == null || raw.isBlank()) {
			throw InventoryException.badRequest(
					"REASON_REQUIRED", "Lý do nhập kho là bắt buộc.",
					Map.of("reasonCode", "Vui lòng chọn lý do nhập kho."));
		}
		try {
			return StockInReason.valueOf(raw.trim().toUpperCase());
		} catch (IllegalArgumentException ex) {
			throw InventoryException.badRequest(
					"INVALID_STOCK_IN_REASON",
					"Lý do nhập kho thủ công không hợp lệ (không chọn tồn ban đầu ở phiếu nhập).",
					Map.of("reasonCode", "Lý do nhập kho không hợp lệ."));
		}
	}
}
