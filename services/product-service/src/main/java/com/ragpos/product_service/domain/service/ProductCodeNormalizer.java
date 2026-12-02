package com.ragpos.product_service.domain.service;

import com.ragpos.common.web.DomainException;

import java.util.Locale;

/** SKU and barcode are compared after trimming, collapsing inner whitespace and upper-casing (SRS 5.3.3.2). */
public final class ProductCodeNormalizer {

    private ProductCodeNormalizer() {
    }

    public static String normalizeSku(String raw) {
        String value = normalize(raw);
        if (value == null) {
            throw DomainException.badRequest("SKU_REQUIRED", "Vui lòng nhập mã SKU.");
        }
        if (value.length() > 60) {
            throw DomainException.badRequest("SKU_TOO_LONG", "Mã SKU tối đa 60 ký tự.");
        }
        return value;
    }

    /** Returns null for blank input so an absent barcode never collides with another product. */
    public static String normalizeBarcode(String raw) {
        String value = normalize(raw);
        if (value != null && value.length() > 80) {
            throw DomainException.badRequest("BARCODE_TOO_LONG", "Mã barcode tối đa 80 ký tự.");
        }
        return value;
    }

    public static String normalizeUnit(String raw) {
        if (raw == null || raw.isBlank()) {
            throw DomainException.badRequest("UNIT_REQUIRED", "Vui lòng nhập đơn vị tính.");
        }
        String value = raw.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (value.length() > 30) {
            throw DomainException.badRequest("UNIT_TOO_LONG", "Đơn vị tính tối đa 30 ký tự.");
        }
        return value;
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
        return value.isEmpty() ? null : value;
    }
}
