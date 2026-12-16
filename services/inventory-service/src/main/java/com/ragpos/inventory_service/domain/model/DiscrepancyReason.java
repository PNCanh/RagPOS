package com.ragpos.inventory_service.domain.model;

import java.util.Locale;
import java.util.Map;

/**
 * Discrepancy reason codes for stock count submission (Plan 04 Task 1 & SC20).
 */
public enum DiscrepancyReason {
	DAMAGED,
	LOST,
	UNRECORDED_SALE,
	WRONG_RECORD,
	UNKNOWN,
	OTHER;

	public static DiscrepancyReason fromCode(String raw) {
		if (raw == null || raw.isBlank()) {
			throw InventoryException.badRequest(
					"REASON_CODE_REQUIRED",
					"Khi có chênh lệch kiểm kê bắt buộc chọn mã lý do.",
					Map.of("reasonCode", "Mã lý do chênh lệch là bắt buộc."));
		}
		try {
			return DiscrepancyReason.valueOf(raw.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException ex) {
			throw InventoryException.badRequest(
					"INVALID_REASON_CODE",
					"Mã lý do chênh lệch không hợp lệ.",
					Map.of("reasonCode", "Mã lý do không thuộc danh sách hỗ trợ."));
		}
	}
}
