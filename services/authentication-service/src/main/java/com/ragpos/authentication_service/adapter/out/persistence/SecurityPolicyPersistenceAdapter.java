package com.ragpos.authentication_service.adapter.out.persistence;

import com.ragpos.authentication_service.adapter.out.persistence.entity.SecurityPolicyEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.SecurityPolicyRepository;
import com.ragpos.authentication_service.application.port.out.SecurityPolicyProvider;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.stream.Collectors;

@Component
public class SecurityPolicyPersistenceAdapter implements SecurityPolicyProvider {

    private final SecurityPolicyRepository securityPolicyRepository;

    public SecurityPolicyPersistenceAdapter(SecurityPolicyRepository securityPolicyRepository) {
        this.securityPolicyRepository = securityPolicyRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public SecurityPolicySet loadPolicies() {
        Map<String, Map<String, Object>> rows = securityPolicyRepository.findAll().stream()
                .collect(Collectors.toMap(SecurityPolicyEntity::getPolicyKey, SecurityPolicyEntity::getPolicyValue));

        return new SecurityPolicySet(
                readInt(rows, SecurityPolicyDefaults.ACCESS_TOKEN_TTL_MINUTES, SecurityPolicyDefaults.DEFAULT_ACCESS_TOKEN_TTL_MINUTES, 1),
                readInt(rows, SecurityPolicyDefaults.REFRESH_TOKEN_TTL_DAYS, SecurityPolicyDefaults.DEFAULT_REFRESH_TOKEN_TTL_DAYS, 1),
                readInt(rows, SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS, SecurityPolicyDefaults.DEFAULT_MAX_FAILED_ATTEMPTS, 1),
                readInt(rows, SecurityPolicyDefaults.OTP_TTL_MINUTES, SecurityPolicyDefaults.DEFAULT_OTP_TTL_MINUTES, 1),
                readInt(rows, SecurityPolicyDefaults.OTP_MAX_ATTEMPTS, SecurityPolicyDefaults.DEFAULT_OTP_MAX_ATTEMPTS, 1),
                readInt(rows, SecurityPolicyDefaults.PASSWORD_MIN_LENGTH, SecurityPolicyDefaults.DEFAULT_PASSWORD_MIN_LENGTH, 1),
                readBoolean(rows, SecurityPolicyDefaults.PASSWORD_REQUIRE_UPPERCASE, SecurityPolicyDefaults.DEFAULT_PASSWORD_REQUIRE_UPPERCASE),
                readBoolean(rows, SecurityPolicyDefaults.PASSWORD_REQUIRE_DIGIT, SecurityPolicyDefaults.DEFAULT_PASSWORD_REQUIRE_DIGIT),
                readBoolean(rows, SecurityPolicyDefaults.PASSWORD_REQUIRE_SPECIAL, SecurityPolicyDefaults.DEFAULT_PASSWORD_REQUIRE_SPECIAL),
                readInt(rows, SecurityPolicyDefaults.PASSWORD_HISTORY_SIZE, SecurityPolicyDefaults.DEFAULT_PASSWORD_HISTORY_SIZE, 0)
        );
    }

    private int readInt(Map<String, Map<String, Object>> rows, String key, int defaultValue, int minValue) {
        Object value = extractValue(rows.get(key));
        int parsed = defaultValue;
        if (value instanceof Number number) {
            parsed = number.intValue();
        } else if (value instanceof String text) {
            try {
                parsed = Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return Math.max(minValue, defaultValue);
            }
        }
        return Math.max(minValue, parsed);
    }

    private boolean readBoolean(Map<String, Map<String, Object>> rows, String key, boolean defaultValue) {
        Object value = extractValue(rows.get(key));
        if (value instanceof Boolean boolValue) {
            return boolValue;
        }
        if (value instanceof String text) {
            return Boolean.parseBoolean(text.trim());
        }
        return defaultValue;
    }

    private Object extractValue(Map<String, Object> policyValue) {
        if (policyValue == null) {
            return null;
        }
        return policyValue.get("value");
    }
}
