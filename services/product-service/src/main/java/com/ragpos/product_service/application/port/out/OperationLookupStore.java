package com.ragpos.product_service.application.port.out;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface OperationLookupStore {

	Optional<OperationStatusView> findByKey(
			UUID tenantId,
			String rawOperationType,
			String requestKey,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions);

	record OperationStatusView(
			String operationType,
			String requestKey,
			String status,
			UUID resourceId,
			String resourceCode,
			String initialStockStatus,
			String errorCode,
			String rejectionClass,
			String errorMessage,
			Instant updatedAt) {

		public static OperationStatusView notFound(String operationType, String requestKey) {
			return new OperationStatusView(
					operationType, requestKey, "NOT_FOUND",
					null, null, null, null, null, null, null);
		}
	}
}
