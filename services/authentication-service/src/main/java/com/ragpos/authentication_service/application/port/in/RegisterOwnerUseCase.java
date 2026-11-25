package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.TenantStatus;

import java.util.UUID;

public interface RegisterOwnerUseCase {

    RegisterOwnerResult registerOwner(RegisterOwnerCommand command);

    record RegisterOwnerCommand(
            String businessName,
            String fullName,
            String phone,
            String email,
            String taxCode,
            String address,
            String password,
            String confirmPassword
    ) {
    }

    record RegisterOwnerResult(
            UUID tenantId,
            UUID ownerUserId,
            String businessName,
            String taxCode,
            TenantStatus status,
            String message
    ) {
    }
}
