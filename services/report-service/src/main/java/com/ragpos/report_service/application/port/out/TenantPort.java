package com.ragpos.report_service.application.port.out;

import java.util.Optional;
import java.util.UUID;

/** Auth's view of a tenant: the time zone that defines a "day" and the reporting currency. */
public interface TenantPort {

    record TenantInfo(String businessName, String timeZone, String currency) {
    }

    /** Empty when Auth does not know the tenant; throws when Auth cannot be reached. */
    Optional<TenantInfo> find(UUID tenantId);
}
