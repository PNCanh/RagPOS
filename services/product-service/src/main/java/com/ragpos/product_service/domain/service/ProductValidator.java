package com.ragpos.product_service.domain.service;

import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.UnitDefinition;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Pure domain validation and normalization rules for Product & Category (P01-P12).
 */
public final class ProductValidator {

	public static final int MAX_PRODUCT_NAME_LENGTH = 200;
	public static final int MAX_CATEGORY_NAME_LENGTH = 150;
	public static final int MAX_SKU_LENGTH = 60;
	public static final int MAX_BARCODE_LENGTH = 80;

	// NUMERIC(18,2) integer max: 16 digits before decimal point
	private static final BigDecimal MAX_SELLING_PRICE_VND = new BigDecimal("9999999999999999");
	// NUMERIC(18,3) max: 15 digits before decimal point + 3 decimals
	private static final BigDecimal MAX_QUANTITY = new BigDecimal("999999999999999.999");
	private static final Pattern ALPHANUMERIC_BARCODE = Pattern.compile("^[A-Za-z0-9]+$");

	private ProductValidator() {
	}

	public static String normalizeProductName(String rawName) {
		if (rawName == null || rawName.trim().isEmpty()) {
			throw ProductException.badRequest(
					"INVALID_PRODUCT_NAME",
					"Tên sản phẩm không được để trống.",
					Map.of("productName", "Tên sản phẩm là bắt buộc."));
		}
		String trimmed = rawName.trim();
		if (trimmed.length() > MAX_PRODUCT_NAME_LENGTH) {
			throw ProductException.badRequest(
					"INVALID_PRODUCT_NAME",
					"Tên sản phẩm vượt quá 200 ký tự.",
					Map.of("productName", "Tên sản phẩm tối đa 200 ký tự."));
		}
		return trimmed;
	}

	public static String normalizeCategoryName(String rawName) {
		if (rawName == null || rawName.trim().isEmpty()) {
			throw ProductException.badRequest(
					"INVALID_CATEGORY_NAME",
					"Tên danh mục không được để trống.",
					Map.of("categoryName", "Tên danh mục là bắt buộc."));
		}
		String trimmed = rawName.trim();
		if (trimmed.length() > MAX_CATEGORY_NAME_LENGTH) {
			throw ProductException.badRequest(
					"INVALID_CATEGORY_NAME",
					"Tên danh mục vượt quá 150 ký tự.",
					Map.of("categoryName", "Tên danh mục tối đa 150 ký tự."));
		}
		return trimmed;
	}

	public static Optional<String> normalizeOptionalSku(String rawSku) {
		if (rawSku == null) {
			return Optional.empty();
		}
		String normalized = rawSku.trim().toUpperCase(Locale.ROOT);
		if (normalized.isEmpty()) {
			return Optional.empty();
		}
		if (normalized.length() > MAX_SKU_LENGTH) {
			throw ProductException.badRequest(
					"INVALID_SKU",
					"Mã SKU vượt quá 60 ký tự.",
					Map.of("sku", "Mã SKU tối đa 60 ký tự."));
		}
		return Optional.of(normalized);
	}

	public static Optional<String> normalizeOptionalBarcode(String rawBarcode) {
		if (rawBarcode == null) {
			return Optional.empty();
		}
		String trimmed = rawBarcode.trim();
		if (trimmed.isEmpty()) {
			return Optional.empty();
		}
		if (trimmed.length() > MAX_BARCODE_LENGTH) {
			throw ProductException.badRequest(
					"INVALID_BARCODE",
					"Mã vạch vượt quá 80 ký tự.",
					Map.of("barcode", "Mã vạch tối đa 80 ký tự."));
		}
		if (!ALPHANUMERIC_BARCODE.matcher(trimmed).matches()) {
			throw ProductException.badRequest(
					"INVALID_BARCODE",
					"Mã vạch chỉ được chứa chữ cái và chữ số.",
					Map.of("barcode", "Mã vạch chỉ chấp nhận ký tự chữ và số (A-Z, a-z, 0-9)."));
		}
		return Optional.of(trimmed);
	}

	public static BigDecimal validateSellingPriceVnd(BigDecimal rawPrice) {
		if (rawPrice == null) {
			throw ProductException.badRequest(
					"INVALID_PRICE",
					"Giá bán là bắt buộc.",
					Map.of("sellingPrice", "Giá bán là bắt buộc."));
		}
		BigDecimal normalized = rawPrice.stripTrailingZeros();
		if (normalized.scale() > 0) {
			throw ProductException.badRequest(
					"INVALID_PRICE",
					"Giá bán VND phải là số nguyên, không có phần lẻ đồng.",
					Map.of("sellingPrice", "Giá bán phải là số nguyên VND."));
		}
		BigDecimal integerPrice = normalized.setScale(0, RoundingMode.UNNECESSARY);
		if (integerPrice.compareTo(BigDecimal.ZERO) <= 0) {
			throw ProductException.badRequest(
					"INVALID_PRICE",
					"Giá bán phải lớn hơn 0.",
					Map.of("sellingPrice", "Giá bán phải lớn hơn 0 VND."));
		}
		if (integerPrice.compareTo(MAX_SELLING_PRICE_VND) > 0) {
			throw ProductException.badRequest(
					"INVALID_PRICE",
					"Giá bán vượt quá giới hạn cho phép.",
					Map.of("sellingPrice", "Giá bán vượt giới hạn lưu trữ."));
		}
		return integerPrice;
	}

	public static BigDecimal validateQuantityForUnit(BigDecimal rawQuantity, UnitDefinition unit) {
		if (rawQuantity == null) {
			throw ProductException.badRequest(
					"INVALID_QUANTITY",
					"Số lượng là bắt buộc.",
					Map.of("quantity", "Số lượng là bắt buộc."));
		}
		if (unit == null) {
			throw ProductException.badRequest("INVALID_UNIT", "Đơn vị tính là bắt buộc.");
		}
		if (rawQuantity.compareTo(BigDecimal.ZERO) < 0) {
			throw ProductException.badRequest(
					"INVALID_QUANTITY",
					"Số lượng không được âm.",
					Map.of("quantity", "Số lượng phải lớn hơn hoặc bằng 0."));
		}
		BigDecimal stripped = rawQuantity.stripTrailingZeros();
		int effectiveScale = Math.max(0, stripped.scale());
		if (effectiveScale > unit.quantityScale()) {
			throw ProductException.badRequest(
					"INVALID_QUANTITY_SCALE",
					"Số lượng vượt quá độ chính xác cho phép của đơn vị tính.",
					Map.of("quantity", "Đơn vị " + unit.code() + " chỉ cho phép tối đa " + unit.quantityScale() + " chữ số thập phân."));
		}
		if (rawQuantity.compareTo(MAX_QUANTITY) > 0) {
			throw ProductException.badRequest(
					"INVALID_QUANTITY",
					"Số lượng vượt quá giới hạn cho phép.",
					Map.of("quantity", "Số lượng vượt giới hạn lưu trữ."));
		}
		return stripped.compareTo(BigDecimal.ZERO) == 0
				? BigDecimal.ZERO
				: stripped.setScale(effectiveScale, RoundingMode.UNNECESSARY);
	}

	public static BigDecimal validateInitialStockQuantity(BigDecimal rawInitialQuantity, UnitDefinition unit) {
		if (rawInitialQuantity == null) {
			return BigDecimal.ZERO;
		}
		return validateQuantityForUnit(rawInitialQuantity, unit);
	}

	/**
	 * P09-P10 line amount rounding rule: exact multiplication followed by single HALF_UP rounding to integer VND.
	 */
	public static BigDecimal calculateLineAmountVnd(BigDecimal quantity, BigDecimal unitPriceVnd, UnitDefinition unit) {
		BigDecimal validQty = validateQuantityForUnit(quantity, unit);
		BigDecimal validPrice = validateSellingPriceVnd(unitPriceVnd);
		return validQty.multiply(validPrice).setScale(0, RoundingMode.HALF_UP);
	}
}
