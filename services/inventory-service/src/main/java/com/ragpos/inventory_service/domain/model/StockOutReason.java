package com.ragpos.inventory_service.domain.model;

import java.util.Map;

public enum StockOutReason {
	DAMAGED(true),
	EXPIRED(false),
	LOSS(true),
	INTERNAL_USE(false),
	GIFT(false),
	RETURN_TO_SUPPLIER(false),
	OTHER(false);

	private final boolean ownerAlertRequired;

	StockOutReason(boolean ownerAlertRequired) {
		this.ownerAlertRequired = ownerAlertRequired;
	}

	public boolean triggersOwnerAlert() {
		return ownerAlertRequired;
	}

	public static StockOutReason parse(String raw) {
		if (raw == null || raw.isBlank()) {
			throw InventoryException.badRequest(
					"REASON_REQUIRED", "Lý do xuất kho là bắt buộc.",
					Map.of("reasonCode", "Vui lòng chọn lý do xuất kho."));
		}
		try {
			return StockOutReason.valueOf(raw.trim().toUpperCase());
		} catch (IllegalArgumentException ex) {
			throw InventoryException.badRequest(
					"INVALID_STOCK_OUT_REASON",
					"Lý do xuất kho không hợp lệ.",
					Map.of("reasonCode", "Lý do xuất kho không hợp lệ."));
		}
	}
}
