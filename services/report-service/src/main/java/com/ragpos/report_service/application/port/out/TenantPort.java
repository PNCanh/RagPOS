package com.ragpos.report_service.application.port.out;

import java.util.Optional;
import java.util.UUID;

/** Tenant metadata used for report dates, currency and CSV headers. */
public interface TenantPort {

    record TenantInfo(String businessName, String timeZone, String currency) {
    }

    Optional<TenantInfo> find(UUID tenantId);
}
