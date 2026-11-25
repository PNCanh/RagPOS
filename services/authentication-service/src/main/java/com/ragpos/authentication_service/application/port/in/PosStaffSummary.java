package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.RoleCode;

import java.util.UUID;

/**
 * Minimal POS staff entry displayed for Quick PIN selection inside a tenant.
 */
public record PosStaffSummary(
        UUID userId,
        String fullName,
        RoleCode role,
        boolean pinConfigured,
        boolean pinLocked,
        boolean mustSetupPin
) {
}
