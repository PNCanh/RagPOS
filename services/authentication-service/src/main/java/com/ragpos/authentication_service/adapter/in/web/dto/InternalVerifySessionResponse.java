package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.VerifyInternalSessionUseCase.VerifySessionResult;
import com.ragpos.authentication_service.domain.model.RoleCode;

import java.util.List;
import java.util.UUID;

public record InternalVerifySessionResponse(
        boolean valid,
        String reason,
        UUID sessionId,
        UUID userId,
        UUID tenantId,
        RoleCode roleCode,
        List<String> permissions,
        boolean mustChangePassword,
        boolean mustSetupPin
) {
    public static InternalVerifySessionResponse from(VerifySessionResult result) {
        return new InternalVerifySessionResponse(
                result.valid(),
                result.reason(),
                result.sessionId(),
                result.userId(),
                result.tenantId(),
                result.roleCode(),
                result.permissions(),
                result.mustChangePassword(),
                result.mustSetupPin()
        );
    }
}
