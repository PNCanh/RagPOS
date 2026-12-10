package com.ragpos.authentication_service.adapter.in.web.dto;

import java.time.Instant;

public record UpdateTenantRequest(
        String businessName,
        String phone,
        String address,
        String timeZone,
        String currency,
        Instant serviceExpiresAt,
        Boolean clearServiceExpiresAt
) {
}
