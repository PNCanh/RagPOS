package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.StaffPermissionUseCase.PermissionOverrideItem;
import com.ragpos.authentication_service.application.port.in.StaffPermissionUseCase.StaffPermissionsView;
import com.ragpos.authentication_service.domain.model.RoleCode;

import java.util.List;
import java.util.UUID;

public record StaffPermissionsResponse(
        UUID userId,
        UUID tenantId,
        RoleCode roleCode,
        List<String> rolePermissions,
        List<PermissionOverrideItem> overrides,
        List<String> effectivePermissions
) {
    public static StaffPermissionsResponse from(StaffPermissionsView view) {
        return new StaffPermissionsResponse(
                view.userId(),
                view.tenantId(),
                view.roleCode(),
                view.rolePermissions(),
                view.overrides(),
                view.effectivePermissions()
        );
    }
}
