package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.PermissionEffect;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.UserStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Use case for FR03 tenant staff administration: list, create, update, lock/disable and per-user permission overrides.
 */
public interface StaffManagementUseCase {

    List<StaffView> listStaff(String rawAccessToken);

    StaffDetailView getStaff(String rawAccessToken, UUID targetUserId);

    List<PermissionCatalogEntry> listPermissionCatalog(String rawAccessToken);

    StaffView createStaff(CreateStaffCommand command);

    StaffView updateStaff(UpdateStaffCommand command);

    StaffView lockStaff(String rawAccessToken, UUID targetUserId);

    StaffView disableStaff(String rawAccessToken, UUID targetUserId);

    StaffDetailView replacePermissions(ReplacePermissionsCommand command);

    record CreateStaffCommand(
            String rawAccessToken,
            String fullName,
            String email,
            String phone,
            RoleCode role,
            String temporaryPassword,
            String confirmTemporaryPassword
    ) {
    }

    record UpdateStaffCommand(
            String rawAccessToken,
            UUID targetUserId,
            String fullName,
            String email,
            String phone,
            RoleCode role
    ) {
    }

    record PermissionOverride(String permissionCode, PermissionEffect effect) {
    }

    record ReplacePermissionsCommand(
            String rawAccessToken,
            UUID targetUserId,
            List<PermissionOverride> overrides
    ) {
    }

    record StaffView(
            UUID userId,
            String fullName,
            String email,
            String phone,
            RoleCode role,
            UserStatus status,
            boolean mustChangePassword,
            boolean mustSetupPin,
            boolean pinConfigured,
            Instant lastLoginAt,
            Instant createdAt
    ) {
    }

    record StaffDetailView(
            StaffView staff,
            List<String> rolePermissions,
            List<PermissionOverride> overrides,
            List<String> effectivePermissions
    ) {
    }

    record PermissionCatalogEntry(String permissionCode, String serviceName, String description) {
    }
}
