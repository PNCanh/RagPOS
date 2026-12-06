package com.ragpos.authentication_service.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Use case for reading and updating the system-wide {@code security_policies} table (SYSTEM_ADMIN only).
 */
public interface SecurityPolicyAdminUseCase {

    List<PolicyView> listPolicies(String rawAccessToken);

    List<PolicyView> updatePolicies(String rawAccessToken, Map<String, Object> values);

    record PolicyView(String key, Object value, Object defaultValue, Instant updatedAt) {
    }
}
