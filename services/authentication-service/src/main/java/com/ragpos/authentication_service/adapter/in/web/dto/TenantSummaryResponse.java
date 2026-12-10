package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.TenantSummaryView;
import com.ragpos.authentication_service.domain.model.TenantStatus;

import java.time.Instant;
import java.util.UUID;

public record TenantSummaryResponse(
        UUID tenantId,
        String businessName,
        String taxCode,
        String phone,
        String address,
        TenantStatus status,
        String timeZone,
        String currency,
        Instant serviceExpiresAt,
        long authVersion,
        Instant createdAt,
        Instant updatedAt
) {
    public static TenantSummaryResponse from(TenantSummaryView view) {
        return new TenantSummaryResponse(
                view.tenantId(),
                view.businessName(),
                view.taxCode(),
                view.phone(),
                view.address(),
                view.status(),
                view.timeZone(),
                view.currency(),
                view.serviceExpiresAt(),
                view.authVersion(),
                view.createdAt(),
                view.updatedAt()
        );
    }
}
