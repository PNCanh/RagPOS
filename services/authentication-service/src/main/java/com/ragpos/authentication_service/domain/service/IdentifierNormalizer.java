package com.ragpos.authentication_service.domain.service;

import com.ragpos.authentication_service.domain.model.AuthException;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure domain utility for normalizing login identifiers and tax codes.
 */
public final class IdentifierNormalizer {

    private static final int MAX_EMAIL_LENGTH = 254;
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final Pattern PHONE_PATTERN = Pattern.compile("^\\+?[0-9]{9,15}$");
    private static final Pattern TAX_CODE_PATTERN = Pattern.compile("^[0-9]{10}(?:-[0-9]{3})?$");

    private IdentifierNormalizer() {
    }

    public static String normalizeEmail(String rawEmail) {
        if (rawEmail == null) {
            return null;
        }
        String trimmed = rawEmail.trim().toLowerCase(Locale.ROOT);
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static String requireValidEmail(String rawEmail) {
        String normalized = normalizeEmail(rawEmail);
        if (normalized == null
                || normalized.length() > MAX_EMAIL_LENGTH
                || !EMAIL_PATTERN.matcher(normalized).matches()) {
            throw AuthException.badRequest("INVALID_EMAIL", "Email không đúng định dạng.");
        }
        return normalized;
    }

    public static String normalizePhone(String rawPhone) {
        if (rawPhone == null) {
            return null;
        }
        String compact = rawPhone.replaceAll("[\\s.\\-()]", "");
        return compact.isEmpty() ? null : compact;
    }

    public static String requireValidPhone(String rawPhone) {
        String normalized = normalizePhone(rawPhone);
        if (normalized == null || !PHONE_PATTERN.matcher(normalized).matches()) {
            throw AuthException.badRequest("INVALID_PHONE", "Số điện thoại không đúng định dạng.");
        }
        return normalized;
    }

    public static String normalizeTaxCode(String rawTaxCode) {
        if (rawTaxCode == null) {
            return null;
        }
        String compact = rawTaxCode.trim().replaceAll("\\s+", "");
        return compact.isEmpty() ? null : compact;
    }

    public static String requireValidTaxCode(String rawTaxCode) {
        String normalized = normalizeTaxCode(rawTaxCode);
        if (normalized == null || !TAX_CODE_PATTERN.matcher(normalized).matches()) {
            throw AuthException.badRequest("INVALID_TAX_CODE", "Mã số thuế phải gồm 10 hoặc 13 chữ số.");
        }
        return normalized;
    }

    public static boolean looksLikeEmail(String identifier) {
        return identifier != null && identifier.contains("@");
    }
}
