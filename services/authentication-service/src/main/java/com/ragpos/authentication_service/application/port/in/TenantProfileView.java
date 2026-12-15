package com.ragpos.authentication_service.application.port.in;

import com.ragpos.authentication_service.domain.model.TenantStatus;

import java.util.UUID;

/** Tenant (hộ kinh doanh) details exposed with a user profile and to other services. */
public record TenantProfileView(
        UUID tenantId,
        String businessName,
        String taxCode,
        String phone,
        String address,
        String timeZone,
        String currency,
        TenantStatus status
) {
}
