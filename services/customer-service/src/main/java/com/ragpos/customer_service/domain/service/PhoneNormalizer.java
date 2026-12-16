package com.ragpos.customer_service.domain.service;

import com.ragpos.common.web.DomainException;

import java.util.regex.Pattern;

/** Phones are stored as the digits the cashier can dial: separators removed, an optional leading '+' kept. */
public final class PhoneNormalizer {

    private static final Pattern SEPARATORS = Pattern.compile("[\\s().-]");
    private static final Pattern VALID = Pattern.compile("\\+?\\d{8,15}");

    private PhoneNormalizer() {
    }

    /** Blank input means "no phone" (null); anything else must be 8–15 digits. */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String phone = SEPARATORS.matcher(raw).replaceAll("");
        if (phone.isEmpty()) {
            return null;
        }
        if (!VALID.matcher(phone).matches()) {
            throw DomainException.badRequest("INVALID_PHONE", "Số điện thoại phải có 8–15 chữ số.");
        }
        return phone;
    }
}
