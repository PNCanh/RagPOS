package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.PosStaffSummary;

import java.util.UUID;

public record PosStaffResponse(
        UUID userId,
        String fullName,
        String role,
        boolean pinConfigured,
        boolean pinLocked,
        boolean mustSetupPin
) {
    public static PosStaffResponse from(PosStaffSummary summary) {
        return new PosStaffResponse(
                summary.userId(),
                summary.fullName(),
                summary.role().name(),
                summary.pinConfigured(),
                summary.pinLocked(),
                summary.mustSetupPin()
        );
    }
}
