package com.ragpos.inventory_service.application.port.out;

import java.util.UUID;

/**
 * T14 integration hook linking damaged-return incidents with stock-count verification (Plan 04 Task 2, Plan 07, D9-03).
 * Implementations MUST make attachCompletedCount idempotent when (tenantId, incidentId, countId) is already linked,
 * reject conflicting countIds, and fail closed when verification/linking cannot complete.
 */
public interface ReturnIncidentLinkPort {

	void validateIncidentForProduct(UUID tenantId, UUID incidentId, UUID productId);

	void attachCompletedCount(UUID tenantId, UUID incidentId, UUID countId);
}
