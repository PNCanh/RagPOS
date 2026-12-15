package com.ragpos.inventory_service.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ragpos.inventory_service.domain.model.InventoryException.LineError;
import com.ragpos.inventory_service.domain.model.RejectionClass;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiErrorResponse(
		String code,
		RejectionClass rejectionClass,
		String message,
		Map<String, String> fieldErrors,
		List<LineError> lineErrors,
		UUID existingVoucherId,
		UUID tenantId,
		UUID productId,
		String operationType,
		Boolean isInitialStock,
		Instant timestamp) {
}
