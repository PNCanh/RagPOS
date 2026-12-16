package com.ragpos.inventory_service.domain.service;

import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.StockStatus;
import java.math.BigDecimal;
import java.util.Map;

/**
 * Pure domain validation & computation rules for Inventory Core (G2, K01-K17, FR-INV01..06).
 */
public final class InventoryRules {

	public static final BigDecimal MAX_NUMERIC_18_3 = new BigDecimal("999999999999999.999");

	private InventoryRules() {
	}

	/**
	 * Available quantity invariant G2: A = S - R (with S >= R >= 0).
	 */
	public static BigDecimal availableQuantity(BigDecimal onHand, BigDecimal reserved) {
		BigDecimal s = onHand == null ? BigDecimal.ZERO : onHand;
		BigDecimal r = reserved == null ? BigDecimal.ZERO : reserved;
		return s.subtract(r);
	}

	/**
	 * Exact ordered status classification per spec §6 K15-K17:
	 * 1. S == 0 -> OUT_OF_STOCK
	 * 2. S > 0 && A == 0 -> ALL_RESERVED
	 * 3. minimum != null && A > 0 && A < minimum -> LOW_STOCK (0 and null never trigger LOW_STOCK)
	 * 4. Otherwise -> NORMAL
	 */
	public static StockStatus computeStatus(BigDecimal onHand, BigDecimal reserved, BigDecimal minimum) {
		BigDecimal s = onHand == null ? BigDecimal.ZERO : onHand;
		if (s.compareTo(BigDecimal.ZERO) == 0) {
			return StockStatus.OUT_OF_STOCK;
		}
		BigDecimal a = availableQuantity(s, reserved);
		if (a.compareTo(BigDecimal.ZERO) <= 0) {
			return StockStatus.ALL_RESERVED;
		}
		if (minimum != null && minimum.compareTo(BigDecimal.ZERO) > 0 && a.compareTo(minimum) < 0) {
			return StockStatus.LOW_STOCK;
		}
		return StockStatus.NORMAL;
	}

	/**
	 * K15-K17 filter "Dưới ngưỡng": matches products when minimum is set > 0 and A < minimum
	 * (including OUT_OF_STOCK / ALL_RESERVED when minimum > 0, never when minimum is NULL or 0).
	 */
	public static boolean isBelowThresholdForFilter(BigDecimal onHand, BigDecimal reserved, BigDecimal minimum) {
		if (minimum == null || minimum.compareTo(BigDecimal.ZERO) <= 0) {
			return false;
		}
		return availableQuantity(onHand, reserved).compareTo(minimum) < 0;
	}

	public static BigDecimal validatePositiveQuantity(BigDecimal quantity, int allowedScale, String fieldName, String label) {
		if (quantity == null) {
			throw InventoryException.badRequest(
					"QUANTITY_REQUIRED", label + " không được để trống.",
					Map.of(fieldName, "Số lượng là bắt buộc."));
		}
		if (quantity.compareTo(BigDecimal.ZERO) <= 0) {
			throw InventoryException.badRequest(
					"INVALID_QUANTITY", label + " phải lớn hơn 0.",
					Map.of(fieldName, "Số lượng phải > 0."));
		}
		if (quantity.compareTo(MAX_NUMERIC_18_3) > 0) {
			throw InventoryException.badRequest(
					"QUANTITY_OUT_OF_RANGE", label + " vượt quá giới hạn lưu trữ NUMERIC(18,3).",
					Map.of(fieldName, "Vượt quá giới hạn tối đa."));
		}
		BigDecimal normalized = normalizeDecimal(quantity);
		if (normalized.scale() > allowedScale) {
			String msg = allowedScale == 0
					? "Đơn vị này chỉ chấp nhận số nguyên."
					: "Đơn vị này chỉ cho phép tối đa " + allowedScale + " chữ số thập phân.";
			throw InventoryException.badRequest("INVALID_QUANTITY_SCALE", msg, Map.of(fieldName, msg));
		}
		return quantity.setScale(allowedScale);
	}

	public static BigDecimal validateNonNegativeQuantity(BigDecimal quantity, int allowedScale, String fieldName, String label) {
		if (quantity == null) {
			throw InventoryException.badRequest(
					"QUANTITY_REQUIRED", label + " không được để trống.",
					Map.of(fieldName, "Số lượng là bắt buộc."));
		}
		if (quantity.compareTo(BigDecimal.ZERO) < 0) {
			throw InventoryException.badRequest(
					"INVALID_QUANTITY", label + " không được âm.",
					Map.of(fieldName, "Số lượng phải >= 0."));
		}
		if (quantity.compareTo(MAX_NUMERIC_18_3) > 0) {
			throw InventoryException.badRequest(
					"QUANTITY_OUT_OF_RANGE", label + " vượt quá giới hạn lưu trữ NUMERIC(18,3).",
					Map.of(fieldName, "Vượt quá giới hạn tối đa."));
		}
		BigDecimal normalized = normalizeDecimal(quantity);
		if (normalized.scale() > allowedScale) {
			String msg = allowedScale == 0
					? "Đơn vị này chỉ chấp nhận số nguyên."
					: "Đơn vị này chỉ cho phép tối đa " + allowedScale + " chữ số thập phân.";
			throw InventoryException.badRequest("INVALID_QUANTITY_SCALE", msg, Map.of(fieldName, msg));
		}
		return quantity.setScale(allowedScale);
	}

	public static BigDecimal validateOptionalNonNegativeMinimum(BigDecimal minimum, int allowedScale) {
		if (minimum == null) {
			return null;
		}
		if (minimum.compareTo(BigDecimal.ZERO) < 0) {
			throw InventoryException.badRequest(
					"INVALID_THRESHOLD", "Ngưỡng cảnh báo không được âm.",
					Map.of("minimumQuantity", "Ngưỡng tối thiểu phải >= 0."));
		}
		if (minimum.compareTo(MAX_NUMERIC_18_3) > 0) {
			throw InventoryException.badRequest(
					"THRESHOLD_OUT_OF_RANGE", "Ngưỡng cảnh báo vượt quá giới hạn lưu trữ.",
					Map.of("minimumQuantity", "Vượt quá giới hạn tối đa."));
		}
		BigDecimal normalized = normalizeDecimal(minimum);
		if (normalized.scale() > allowedScale) {
			String msg = allowedScale == 0
					? "Đơn vị này chỉ chấp nhận ngưỡng số nguyên."
					: "Đơn vị này chỉ cho phép tối đa " + allowedScale + " chữ số thập phân.";
			throw InventoryException.badRequest("INVALID_THRESHOLD_SCALE", msg, Map.of("minimumQuantity", msg));
		}
		return minimum.setScale(allowedScale);
	}

	public static String validateRequiredReasonDetailIfOther(boolean isOther, String rawDetail, String fieldName) {
		String trimmed = rawDetail == null ? null : rawDetail.trim();
		if (trimmed != null && trimmed.isEmpty()) {
			trimmed = null;
		}
		if (isOther && trimmed == null) {
			throw InventoryException.badRequest(
					"REASON_DETAIL_REQUIRED", "Khi chọn lý do Khác bắt buộc phải nhập mô tả chi tiết.",
					Map.of(fieldName, "Mô tả lý do Khác không được để trống."));
		}
		if (trimmed != null && trimmed.length() > 500) {
			throw InventoryException.badRequest(
					"REASON_DETAIL_TOO_LONG", "Mô tả lý do tối đa 500 ký tự.",
					Map.of(fieldName, "Tối đa 500 ký tự."));
		}
		return trimmed;
	}

	public static String normalizeOptionalBounded(String raw, int maxLen, String fieldName, String label) {
		if (raw == null) {
			return null;
		}
		String trimmed = raw.trim();
		if (trimmed.isEmpty()) {
			return null;
		}
		if (trimmed.length() > maxLen) {
			throw InventoryException.badRequest(
					"TEXT_TOO_LONG", label + " tối đa " + maxLen + " ký tự.",
					Map.of(fieldName, "Tối đa " + maxLen + " ký tự."));
		}
		return trimmed;
	}

	private static BigDecimal normalizeDecimal(BigDecimal value) {
		BigDecimal stripped = value.stripTrailingZeros();
		return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
	}
}
