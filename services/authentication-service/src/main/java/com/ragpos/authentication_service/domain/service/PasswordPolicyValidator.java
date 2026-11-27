package com.ragpos.authentication_service.domain.service;

import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Validates passwords and 6-digit Quick PIN values against active security policies.
 */
public final class PasswordPolicyValidator {

    private static final int MAX_PASSWORD_BYTES = 72;
    private static final Pattern PIN_PATTERN = Pattern.compile("^[0-9]{6}$");

    private PasswordPolicyValidator() {
    }

    public static List<String> validatePassword(String rawPassword, SecurityPolicySet policy) {
        List<String> violations = new ArrayList<>();
        if (rawPassword == null || rawPassword.length() < policy.passwordMinLength()) {
            violations.add("Mật khẩu phải có ít nhất " + policy.passwordMinLength() + " ký tự.");
        }
        if (rawPassword != null) {
            if (rawPassword.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
                violations.add("Mật khẩu không được vượt quá " + MAX_PASSWORD_BYTES + " bytes.");
            }
            if (policy.passwordRequireUppercase() && rawPassword.chars().noneMatch(Character::isUpperCase)) {
                violations.add("Mật khẩu phải chứa ít nhất 1 chữ cái viết hoa.");
            }
            if (policy.passwordRequireDigit() && rawPassword.chars().noneMatch(Character::isDigit)) {
                violations.add("Mật khẩu phải chứa ít nhất 1 chữ số.");
            }
            if (policy.passwordRequireSpecial() && rawPassword.chars().allMatch(Character::isLetterOrDigit)) {
                violations.add("Mật khẩu phải chứa ít nhất 1 ký tự đặc biệt.");
            }
        }
        return violations;
    }

    public static void requireValidPassword(String rawPassword, SecurityPolicySet policy) {
        List<String> violations = validatePassword(rawPassword, policy);
        if (!violations.isEmpty()) {
            throw AuthException.badRequest("WEAK_PASSWORD", String.join(" ", violations));
        }
    }

    public static void requireValidPin(String rawPin) {
        if (rawPin == null || !PIN_PATTERN.matcher(rawPin).matches()) {
            throw AuthException.badRequest("INVALID_PIN", "Mã PIN phải gồm đúng 6 chữ số.");
        }
    }
}
