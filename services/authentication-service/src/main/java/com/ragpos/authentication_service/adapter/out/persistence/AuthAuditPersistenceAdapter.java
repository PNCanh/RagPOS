package com.ragpos.authentication_service.adapter.out.persistence;

import com.ragpos.authentication_service.adapter.out.persistence.entity.AuthAuditLogEntity;
import com.ragpos.authentication_service.adapter.out.persistence.repository.AuthAuditLogRepository;
import com.ragpos.authentication_service.application.port.out.AuthAuditLogger;
import com.ragpos.authentication_service.domain.model.AuditResult;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class AuthAuditPersistenceAdapter implements AuthAuditLogger {

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "passwordhash", "newpassword", "currentpassword",
            "pin", "pinhash", "newpin", "confirmpin", "currentpin", "rawpin",
            "otp", "code", "codehash",
            "token", "accesstoken", "refreshtoken", "secret", "jwt"
    );

    private final AuthAuditLogRepository auditLogRepository;

    public AuthAuditPersistenceAdapter(AuthAuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void log(
            UUID tenantId,
            UUID actorUserId,
            UUID targetUserId,
            String action,
            String sourceService,
            AuditResult result,
            Map<String, Object> details
    ) {
        persistAuditEntry(tenantId, actorUserId, targetUserId, action, sourceService, result, details);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void logWithinTransaction(
            UUID tenantId,
            UUID actorUserId,
            UUID targetUserId,
            String action,
            String sourceService,
            AuditResult result,
            Map<String, Object> details
    ) {
        persistAuditEntry(tenantId, actorUserId, targetUserId, action, sourceService, result, details);
    }

    private void persistAuditEntry(
            UUID tenantId,
            UUID actorUserId,
            UUID targetUserId,
            String action,
            String sourceService,
            AuditResult result,
            Map<String, Object> details
    ) {
        AuthAuditLogEntity entity = new AuthAuditLogEntity();
        entity.setTenantId(tenantId);
        entity.setActorUserId(actorUserId);
        entity.setTargetUserId(targetUserId);
        entity.setAction(action);
        entity.setSourceService(sourceService == null ? "authentication-service" : sourceService);
        entity.setResult(result);
        entity.setDetails(sanitizeMap(details));
        entity.setOccurredAt(Instant.now());
        auditLogRepository.save(entity);
    }

    static Map<String, Object> sanitizeMap(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            if (isSensitiveKey(key)) {
                sanitized.put(key, "[REDACTED]");
            } else {
                sanitized.put(key, sanitizeValue(entry.getValue()));
            }
        }
        return sanitized;
    }

    private static Object sanitizeValue(Object value) {
        if (value instanceof Map<?, ?> mapValue) {
            Map<String, Object> nested = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : mapValue.entrySet()) {
                if (entry.getKey() != null) {
                    nested.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            return sanitizeMap(nested);
        }
        if (value instanceof List<?> listValue) {
            return listValue.stream().map(AuthAuditPersistenceAdapter::sanitizeValue).toList();
        }
        return value;
    }

    private static boolean isSensitiveKey(String key) {
        String normalized = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
        return SENSITIVE_KEYS.contains(normalized)
                || normalized.contains("password")
                || normalized.contains("token")
                || normalized.contains("secret")
                || normalized.endsWith("otp")
                || normalized.equals("pin");
    }
}
