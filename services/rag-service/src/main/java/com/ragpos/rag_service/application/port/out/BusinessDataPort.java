package com.ragpos.rag_service.application.port.out;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Read-only data of the caller's household, fetched from report-, order-, inventory-, product- and authentication-service with the caller's
 * own credentials so each service applies its usual permissions and tenant scope. Results are the services' JSON as is.
 * Failures are {@link com.ragpos.common.web.DomainException}s: 403 when the caller may not see the data.
 */
public interface BusinessDataPort {

    /** The caller's credentials as received (Authorization header and/or session cookie), forwarded unchanged. */
    record Caller(String authorization, String cookie) {
    }

    /** GET /api/reports/revenue (report.view), grouped by day. */
    JsonNode revenue(Caller caller, LocalDate from, LocalDate to);

    /** GET /api/reports/products (report.view); sort: revenue or quantity. */
    JsonNode products(Caller caller, LocalDate from, LocalDate to, String sort);

    /** GET /api/orders, newest first; status may be null. */
    JsonNode orders(Caller caller, Instant createdFrom, Instant createdTo, String status, int page, int size);

    /** GET /api/inventory/balances?q=&page=&size= (inventory.read); size at most 100. */
    JsonNode balances(Caller caller, String query, int page, int size);

    /** GET /api/products?q=&page=&size= (product.read); size at most 100. */
    JsonNode catalog(Caller caller, String query, int page, int size);

    /** GET /api/auth/staff (staff.read): every account of the household, the owner included. */
    JsonNode staff(Caller caller);

    /** GET /api/auth/staff/{userId}/permissions (staff.read): role permissions, ALLOW/DENY overrides, effective permissions. */
    JsonNode staffPermissions(Caller caller, UUID userId);

    /** GET /api/inventory/ledger/stock (inventory.history.read). */
    JsonNode ledger(Caller caller, UUID productId, Instant from, Instant to, int size);
}
