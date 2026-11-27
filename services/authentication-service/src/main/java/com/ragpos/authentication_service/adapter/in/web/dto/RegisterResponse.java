package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.RegisterOwnerUseCase.RegisterOwnerResult;
import com.ragpos.authentication_service.domain.model.TenantStatus;

import java.util.UUID;

public record RegisterResponse(
        UUID tenantId,
        UUID ownerUserId,
        String businessName,
        String taxCode,
        TenantStatus status,
        String message
) {
    public static RegisterResponse from(RegisterOwnerResult result) {
        return new RegisterResponse(
                result.tenantId(),
                result.ownerUserId(),
                result.businessName(),
                result.taxCode(),
                result.status(),
                result.message()
        );
    }
}
