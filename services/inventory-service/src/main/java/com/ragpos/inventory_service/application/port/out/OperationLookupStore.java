package com.ragpos.inventory_service.application.port.out;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface OperationLookupStore {

	Optional<OperationStatusView> findPublicByKey(
			UUID tenantId,
			String rawOperationType,
			String requestKey,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions);

	InternalOperationView findInternalInitialStockOp(
			UUID tenantId,
			String operationType,
			String requestKey);

	InternalOrderOperationView findInternalOrderOp(
			UUID tenantId,
			String operationType,
			String requestKey);

	record OperationStatusView(
			String operationType,
			String requestKey,
			String status,
			UUID resourceId,
			String resourceCode,
			String errorCode,
			String rejectionClass,
			String errorMessage,
			Instant updatedAt) {

		public static OperationStatusView notFound(String operationType, String requestKey) {
			return new OperationStatusView(
					operationType, requestKey, "NOT_FOUND",
					null, null, null, null, null, null);
		}
	}

	record InternalOperationView(
			String operationType,
			String requestKey,
			String status,
			UUID resourceId,
			UUID voucherId,
			UUID tenantId,
			UUID productId,
			Boolean isInitialStock,
			String errorCode,
			String rejectionClass,
			String errorMessage,
			Instant updatedAt) {

		public static InternalOperationView notFound(String operationType, String requestKey, UUID tenantId) {
			return new InternalOperationView(
					operationType, requestKey, "NOT_FOUND",
					null, null, tenantId, null, null, null, null, null, null);
		}
	}

	record InternalOrderOperationView(
			String operationType,
			String requestKey,
			String status,
			UUID resourceId,
			UUID reservationId,
			UUID orderId,
			UUID tenantId,
			String errorCode,
			String rejectionClass,
			String errorMessage,
			Instant updatedAt) {

		public static InternalOrderOperationView notFound(String operationType, String requestKey, UUID tenantId) {
			return new InternalOrderOperationView(
					operationType, requestKey, "NOT_FOUND",
					null, null, null, tenantId, null, null, null, null);
		}
	}
}
