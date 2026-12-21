package com.ragpos.inventory_service.domain.model;

import java.util.Map;

public enum InventoryOperationType {
	INIT_ZERO_BALANCE(false),
	INITIAL_STOCK(false),
	STOCK_IN(true),
    CONFIRM_RETURN_RECEIPT(true),
    REPORT_RETURN_DISCREPANCY(true),
	STOCK_OUT(true),
	COMPENSATE_STOCK(true),
	UPDATE_THRESHOLD(true),
	OPEN_COUNT_SESSION(true),
	EXTEND_COUNT_SESSION(true),
	CANCEL_COUNT_SESSION(true),
	SUBMIT_COUNT(true),
	APPROVE_ADJUSTMENT(true),
	REJECT_ADJUSTMENT(true),
	WITHDRAW_ADJUSTMENT(true),
	RESERVE_ORDER(false),
	RELEASE_RESERVATION(false),
	ISSUE_ORDER(false),
	RECHECK_RESERVATION(true);

	private final boolean publicLookupAllowed;

	InventoryOperationType(boolean publicLookupAllowed) {
		this.publicLookupAllowed = publicLookupAllowed;
	}

	public boolean isPublicLookupAllowed() {
		return publicLookupAllowed;
	}

	public static InventoryOperationType fromCode(String raw) {
		if (raw == null || raw.isBlank()) {
			throw InventoryException.badRequest(
					"INVALID_OPERATION_TYPE", "Loại thao tác không hợp lệ.",
					Map.of("operationType", "operationType là bắt buộc."));
		}
		try {
			return InventoryOperationType.valueOf(raw.trim().toUpperCase());
		} catch (IllegalArgumentException ex) {
			throw InventoryException.badRequest(
					"INVALID_OPERATION_TYPE", "Loại thao tác không được hỗ trợ.",
					Map.of("operationType", "Giá trị operationType không hợp lệ."));
		}
	}
}
