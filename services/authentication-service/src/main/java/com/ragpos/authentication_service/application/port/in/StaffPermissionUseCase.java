package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.PermissionEffect;
import com.ragpos.authentication_service.domain.model.RoleCode;

import java.util.List;
import java.util.UUID;

/**
 * Manages explicit ALLOW/DENY user permission overrides inside a tenant.
 */
public interface StaffPermissionUseCase {

    StaffPermissionsView getStaffPermissions(String rawAccessToken, UUID targetUserId);

    StaffPermissionsView replaceStaffPermissions(ReplaceStaffPermissionsCommand command);

    record PermissionOverrideItem(String permissionCode, PermissionEffect effect) {
    }

    record ReplaceStaffPermissionsCommand(
            String rawAccessToken,
            UUID targetUserId,
            List<PermissionOverrideItem> overrides
    ) {
    }

    record StaffPermissionsView(
            UUID userId,
            UUID tenantId,
            RoleCode roleCode,
            List<String> rolePermissions,
            List<PermissionOverrideItem> overrides,
            List<String> effectivePermissions
    ) {
    }
}
