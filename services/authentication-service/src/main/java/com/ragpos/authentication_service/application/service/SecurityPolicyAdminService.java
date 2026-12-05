package com.ragpos.authentication_service.application.service;

import com.ragpos.authentication_service.adapter.out.persistence.entity.SecurityPolicyEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.SecurityPolicyRepository;
import com.ragpos.authentication_service.application.port.in.SecurityPolicyAdminUseCase;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.domain.model.AuditResult;
import com.ragpos.authentication_service.domain.model.AuthException;
import com.ragpos.authentication_service.domain.model.SecurityPolicyDefaults;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * SYSTEM_ADMIN read/update of {@code security_policies}. Only keys known to {@link SecurityPolicyDefaults} are accepted,
 * values are bounded, and every change is audited as {@code POLICY_UPDATE}.
 */
@Service
public class SecurityPolicyAdminService implements SecurityPolicyAdminUseCase {

    private static final String SOURCE_SERVICE = "authentication-service";
    private static final String REQUIRED_PERMISSION = "policy.manage";

    private record Bounds(int min, int max) {
    }

    private static final Map<String, Bounds> INT_BOUNDS = Map.of(
            SecurityPolicyDefaults.ACCESS_TOKEN_TTL_MINUTES, new Bounds(5, 1440),
            SecurityPolicyDefaults.REFRESH_TOKEN_TTL_DAYS, new Bounds(1, 90),
            SecurityPolicyDefaults.MAX_FAILED_ATTEMPTS, new Bounds(3, 10),
            SecurityPolicyDefaults.OTP_TTL_MINUTES, new Bounds(1, 60),
            SecurityPolicyDefaults.OTP_MAX_ATTEMPTS, new Bounds(1, 10),
            SecurityPolicyDefaults.PASSWORD_MIN_LENGTH, new Bounds(6, 64),
            SecurityPolicyDefaults.PASSWORD_HISTORY_SIZE, new Bounds(0, 24)
    );

    private final SecurityPolicyRepository securityPolicyRepository;
    private final AuthAuditLogger authAuditLogger;
    private final SystemAdminAccessSupport adminAccess;

    public SecurityPolicyAdminService(
            SecurityPolicyRepository securityPolicyRepository,
            AuthAuditLogger authAuditLogger,
            SystemAdminAccessSupport adminAccess
    ) {
        this.securityPolicyRepository = securityPolicyRepository;
        this.authAuditLogger = authAuditLogger;
        this.adminAccess = adminAccess;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PolicyView> listPolicies(String rawAccessToken) {
        adminAccess.requireSystemAdmin(rawAccessToken, REQUIRED_PERMISSION, "POLICY_LIST");
        return currentPolicies();
    }

    @Override
    @Transactional(noRollbackFor = AuthException.class)
    public List<PolicyView> updatePolicies(String rawAccessToken, Map<String, Object> values) {
        UserEntity admin = adminAccess.requireSystemAdmin(rawAccessToken, REQUIRED_PERMISSION, "POLICY_UPDATE");
        if (values == null || values.isEmpty()) {
            throw AuthException.badRequest("VALIDATION_ERROR", "Không có chính sách nào để cập nhật.");
        }

        Map<String, Object> defaults = SecurityPolicyDefaults.allDefaults();
        Map<String, Object> accepted = new LinkedHashMap<>();
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String key = entry.getKey();
            Object defaultValue = defaults.get(key);
            if (defaultValue == null) {
                fieldErrors.put(key, "Khóa chính sách không được hỗ trợ.");
                continue;
            }
            Object parsed = coerce(key, defaultValue, entry.getValue(), fieldErrors);
            if (parsed != null) {
                accepted.put(key, parsed);
            }
        }
        if (!fieldErrors.isEmpty()) {
            authAuditLogger.log(null, admin.getUserId(), null, "POLICY_UPDATE", SOURCE_SERVICE, AuditResult.FAILED,
                    Map.of("reason", "INVALID_POLICY_VALUES", "fields", String.join(",", fieldErrors.keySet())));
            throw AuthException.badRequest("INVALID_POLICY_VALUES", "Giá trị chính sách không hợp lệ.", fieldErrors);
        }

        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, Object> entry : accepted.entrySet()) {
            SecurityPolicyEntity entity = securityPolicyRepository.findById(entry.getKey()).orElseGet(() -> {
                SecurityPolicyEntity created = new SecurityPolicyEntity();
                created.setPolicyKey(entry.getKey());
                return created;
            });
            Object previous = entity.getPolicyValue() == null ? null : entity.getPolicyValue().get("value");
            if (!entry.getValue().equals(previous)) {
                changed.add(entry.getKey());
            }
            entity.setPolicyValue(Map.of("value", entry.getValue()));
            entity.setModifiedBy(admin.getUserId());
            securityPolicyRepository.save(entity);
        }
        authAuditLogger.log(null, admin.getUserId(), null, "POLICY_UPDATE", SOURCE_SERVICE, AuditResult.SUCCEEDED,
                Map.of("changedKeys", changed, "values", accepted));
        return currentPolicies();
    }

    private Object coerce(String key, Object defaultValue, Object raw, Map<String, String> fieldErrors) {
        if (defaultValue instanceof Boolean) {
            if (raw instanceof Boolean bool) {
                return bool;
            }
            if (raw instanceof String text && (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false"))) {
                return Boolean.parseBoolean(text);
            }
            fieldErrors.put(key, "Giá trị phải là true hoặc false.");
            return null;
        }
        Integer parsed = null;
        if (raw instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue())) {
            parsed = number.intValue();
        } else if (raw instanceof String text) {
            try {
                parsed = Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                parsed = null;
            }
        }
        Bounds bounds = INT_BOUNDS.getOrDefault(key, new Bounds(1, Integer.MAX_VALUE));
        if (parsed == null || parsed < bounds.min() || parsed > bounds.max()) {
            fieldErrors.put(key, "Giá trị phải là số nguyên từ " + bounds.min() + " đến " + bounds.max() + ".");
            return null;
        }
        return parsed;
    }

    private List<PolicyView> currentPolicies() {
        Map<String, SecurityPolicyEntity> rows = securityPolicyRepository.findAll().stream()
                .collect(Collectors.toMap(SecurityPolicyEntity::getPolicyKey, Function.identity()));
        List<PolicyView> views = new ArrayList<>();
        for (Map.Entry<String, Object> entry : SecurityPolicyDefaults.allDefaults().entrySet()) {
            SecurityPolicyEntity row = rows.get(entry.getKey());
            Object value = row == null || row.getPolicyValue() == null ? null : row.getPolicyValue().get("value");
            views.add(new PolicyView(
                    entry.getKey(),
                    value == null ? entry.getValue() : value,
                    entry.getValue(),
                    row == null ? null : row.getUpdatedAt()
            ));
        }
        return views;
    }
}
