package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.AuthenticatedUserView;
import com.ragpos.authentication_service.application.port.in.TenantProfileView;
import com.ragpos.authentication_service.domain.model.RoleCode;

import java.util.List;
import java.util.UUID;

public record UserProfileResponse(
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
    public static UserProfileResponse from(AuthenticatedUserView view) {
        return new UserProfileResponse(
                view.userId(),
                view.tenantId(),
                view.businessName(),
                view.fullName(),
                view.email(),
                view.phone(),
                view.role(),
                view.permissions(),
                view.mustChangePassword(),
                view.mustSetupPin(),
                view.tenant()
        );
    }
}
