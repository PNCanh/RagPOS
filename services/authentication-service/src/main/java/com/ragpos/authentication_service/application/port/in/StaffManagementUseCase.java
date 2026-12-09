package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.UserStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Tenant-scoped staff lifecycle management (list, create, update, lock, disable).
 */
public interface StaffManagementUseCase {

    List<StaffMemberView> listStaff(String rawAccessToken, RoleCode roleFilter, UserStatus statusFilter, String search);

    StaffMemberView createStaff(CreateStaffCommand command);

    StaffMemberView updateStaff(UpdateStaffCommand command);

    StaffMemberView lockStaff(String rawAccessToken, UUID targetUserId);

    StaffMemberView disableStaff(String rawAccessToken, UUID targetUserId);

    record CreateStaffCommand(
            String rawAccessToken,
            String fullName,
            String email,
            String phone,
            RoleCode roleCode,
            String temporaryPassword
    ) {
    }

    record UpdateStaffCommand(
            String rawAccessToken,
            UUID targetUserId,
            String fullName,
            String email,
            String phone,
            RoleCode roleCode
    ) {
    }

    record StaffMemberView(
            UUID userId,
            UUID tenantId,
            String fullName,
            String email,
            String phone,
            RoleCode roleCode,
            UserStatus status,
            boolean mustChangePassword,
            boolean mustSetupPin,
            boolean pinLocked,
            Instant lastLoginAt,
            Instant createdAt
    ) {
    }
}
