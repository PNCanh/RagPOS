package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.RoleCode;

import java.util.List;
import java.util.UUID;

/**
 * Public user profile and effective authorization snapshot returned for authenticated sessions.
 * {@code tenant} is null for system administrators.
 */
public record AuthenticatedUserView(
        UUID userId,
        UUID tenantId,
        String businessName,
        String fullName,
        String email,
        String phone,
        RoleCode role,
        List<String> permissions,
        boolean mustChangePassword,
        boolean mustSetupPin,
        TenantProfileView tenant
) {
}
