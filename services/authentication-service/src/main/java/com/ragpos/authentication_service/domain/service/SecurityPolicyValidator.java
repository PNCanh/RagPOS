package com.ragpos.authentication_service.domain.service;

import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;

import java.util.Map;

/**
 * Validates canonical {@code security_policies} keys, runtime value types, and safe ranges.
 */
public final class SecurityPolicyValidator {

    private SecurityPolicyValidator() {
    }

    public static Object validateAndNormalize(String policyKey, Object rawValue) {
        if (policyKey == null || policyKey.isBlank()) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Mã chính sách bảo mật không được để trống.");
        }
        if (rawValue == null) {
            throw invalidValue(policyKey, "Giá trị chính sách bảo mật không được để trống.");
        }

        return switch (policyKey) {
            case SecurityPolicyDefaults.ACCESS_TOKEN_TTL_MINUTES -> requireIntRange(policyKey, rawValue, 1, 1440);
            case SecurityPolicyDefaults.REFRESH_TOKEN_TTL_DAYS -> requireIntRange(policyKey, rawValue, 1, 365);
            case SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS -> requireIntRange(policyKey, rawValue, 1, 20);
            case SecurityPolicyDefaults.OTP_TTL_MINUTES -> requireIntRange(policyKey, rawValue, 1, 60);
            case SecurityPolicyDefaults.OTP_MAX_ATTEMPTS -> requireIntRange(policyKey, rawValue, 1, 20);
            case SecurityPolicyDefaults.PASSWORD_MIN_LENGTH -> requireIntRange(policyKey, rawValue, 6, 128);
            case SecurityPolicyDefaults.PASSWORD_HISTORY_SIZE -> requireIntRange(policyKey, rawValue, 0, 24);
            case SecurityPolicyDefaults.PASSWORD_REQUIRE_UPPERCASE,
                 SecurityPolicyDefaults.PASSWORD_REQUIRE_DIGIT,
                 SecurityPolicyDefaults.PASSWORD_REQUIRE_SPECIAL -> requireBoolean(policyKey, rawValue);
            default -> throw AuthException.badRequest(
                    "UNKNOWN_POLICY_KEY",
                    "Chính sách bảo mật không được hỗ trợ: " + policyKey,
                    Map.of(policyKey, "Chính sách bảo mật không hợp lệ.")
            );
        };
    }

    private static Integer requireIntRange(String policyKey, Object rawValue, int min, int max) {
        if (!(rawValue instanceof Integer) && !(rawValue instanceof Long) && !(rawValue instanceof Short)) {
            throw invalidValue(policyKey, "Giá trị phải là số nguyên trong khoảng " + min + " đến " + max + ".");
        }
        long longValue = ((Number) rawValue).longValue();
        if (longValue < min || longValue > max) {
            throw invalidValue(policyKey, "Giá trị phải nằm trong khoảng từ " + min + " đến " + max + ".");
        }
        return (int) longValue;
    }

    private static Boolean requireBoolean(String policyKey, Object rawValue) {
        if (!(rawValue instanceof Boolean boolValue)) {
            throw invalidValue(policyKey, "Giá trị phải là kiểu boolean (true/false).");
        }
        return boolValue;
    }

    private static AuthException invalidValue(String policyKey, String detail) {
        return AuthException.badRequest(
                "INVALID_POLICY_VALUE",
                "Giá trị không hợp lệ cho " + policyKey + ": " + detail,
                Map.of(policyKey, detail)
        );
    }
}
