package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.StaffSupportUseCase.StaffSupportResult;

import java.util.UUID;

public record StaffSupportResponse(
        UUID userId,
        String fullName,
        String roleCode,
        String status,
        boolean mustChangePassword,
        boolean mustSetupPin,
        boolean pinLocked,
        String message
) {
    public static StaffSupportResponse from(StaffSupportResult result) {
        return new StaffSupportResponse(
                result.userId(),
                result.fullName(),
                result.roleCode().name(),
                result.status().name(),
                result.mustChangePassword(),
                result.mustSetupPin(),
                result.pinLocked(),
                result.message()
        );
    }
}
