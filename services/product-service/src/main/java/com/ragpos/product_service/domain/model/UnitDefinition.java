package com.ragpos.product_service.domain.model;

import java.util.Locale;
import java.util.Map;

/**
 * Fixed 10 product units per P06-P08. Immutable after product creation.
 */
public enum UnitDefinition {
	CAI("cai", 0),
	CHAI("chai", 0),
	LON("lon", 0),
	HOP("hop", 0),
	GOI("goi", 0),
	TUI("tui", 0),
	THUNG("thung", 0),
	BO("bo", 0),
	KG("kg", 3),
	LIT("lit", 3);

	private final String code;
	private final int quantityScale;

	UnitDefinition(String code, int quantityScale) {
		this.code = code;
		this.quantityScale = quantityScale;
	}

	public String code() {
		return code;
	}

	public int quantityScale() {
		return quantityScale;
	}

	public static UnitDefinition fromCode(String rawCode) {
		if (rawCode == null || rawCode.isBlank()) {
			throw ProductException.badRequest(
					"INVALID_UNIT",
					"Đơn vị tính không hợp lệ.",
					Map.of("unitCode", "Đơn vị tính là bắt buộc."));
		}
		String normalized = rawCode.trim().toLowerCase(Locale.ROOT);
		for (UnitDefinition unit : values()) {
			if (unit.code.equals(normalized)) {
				return unit;
			}
		}
		throw ProductException.badRequest(
				"INVALID_UNIT",
				"Đơn vị tính không thuộc danh sách hỗ trợ.",
				Map.of("unitCode", "Chỉ hỗ trợ 10 đơn vị cố định: cai, chai, lon, hop, goi, tui, thung, bo, kg, lit."));
	}
}
