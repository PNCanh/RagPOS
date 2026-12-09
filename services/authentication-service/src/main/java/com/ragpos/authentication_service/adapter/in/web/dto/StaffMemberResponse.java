package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.StaffManagementUseCase.StaffMemberView;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.UserStatus;

import java.time.Instant;
import java.util.UUID;

public record StaffMemberResponse(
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
    public static StaffMemberResponse from(StaffMemberView view) {
        return new StaffMemberResponse(
                view.userId(),
                view.tenantId(),
                view.fullName(),
                view.email(),
                view.phone(),
                view.roleCode(),
                view.status(),
                view.mustChangePassword(),
                view.mustSetupPin(),
                view.pinLocked(),
                view.lastLoginAt(),
                view.createdAt()
        );
    }
}
