package com.ragpos.product_service.application.port.out;

import com.ragpos.product_service.domain.model.InitialStockIntentType;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * Port for communicating with Inventory Service internal endpoints (Plan 01 Task 6, Plan 02 Task 3, V4-02).
 * Restricted strictly to:
 * - POST /internal/inventory/balances/initialize
 * - POST /internal/inventory/initial-stock
 * - GET /internal/inventory/operations/{INIT_ZERO_BALANCE|INITIAL_STOCK}/{requestKey}?tenantId=...
 */
public interface InventoryProvisionClient {

	ProvisionOutcome initializeZeroBalance(UUID tenantId, UUID productId, String requestKey);

	ProvisionOutcome recordPositiveInitialStock(
			UUID tenantId,
			UUID productId,
			UUID actorUserId,
			BigDecimal quantity,
			String requestKey);

	OperationReconcileOutcome lookupOperation(
			UUID tenantId,
			InitialStockIntentType intentType,
			String requestKey);

	sealed interface ProvisionOutcome permits
			ProvisionOutcome.Succeeded,
			ProvisionOutcome.AlreadyRecorded,
			ProvisionOutcome.DefinitiveFailure,
			ProvisionOutcome.TransientFailure {

		record Succeeded(UUID voucherId) implements ProvisionOutcome {
		}

		/**
		 * Returned on 409 INITIAL_STOCK_ALREADY_RECORDED.
		 * V4-02 / D3-05: Only trusted as verified if tenantId & productId match,
		 * business reference confirms INITIAL_STOCK, and (for positive stock) existingVoucherId != null.
		 */
		record AlreadyRecorded(
				UUID existingVoucherId,
				UUID verifiedTenantId,
				UUID verifiedProductId,
				String operationType,
				Boolean isInitialStock) implements ProvisionOutcome {
		}

		record DefinitiveFailure(String errorCode, String message) implements ProvisionOutcome {
		}

		record TransientFailure(String errorCode, String message) implements ProvisionOutcome {
		}
	}

	sealed interface OperationReconcileOutcome permits
			OperationReconcileOutcome.FoundSucceeded,
			OperationReconcileOutcome.FoundFailed,
			OperationReconcileOutcome.NotFoundOrInProgress,
			OperationReconcileOutcome.Unavailable {

		record FoundSucceeded(
				UUID voucherId,
				UUID verifiedTenantId,
				UUID verifiedProductId,
				String operationType,
				Boolean isInitialStock) implements OperationReconcileOutcome {
		}

		record FoundFailed(String errorCode, String message) implements OperationReconcileOutcome {
		}

		record NotFoundOrInProgress() implements OperationReconcileOutcome {
		}

		record Unavailable(String errorCode, String message) implements OperationReconcileOutcome {
		}
	}
}
