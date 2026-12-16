package com.ragpos.product_service.application.port.out;

import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InitialStockStore {

	Optional<InitialStockIntentRecord> findByProductId(UUID tenantId, UUID productId);

	default ClaimLeaseResult claimForAttempt(
			UUID tenantId,
			UUID productId,
			boolean manualRetry,
			UUID retryActorId,
			Instant now,
			Duration leaseDuration) {
		return claimForAttempt(tenantId, productId, manualRetry, retryActorId, now, leaseDuration, null, null);
	}

	ClaimLeaseResult claimForAttempt(
			UUID tenantId,
			UUID productId,
			boolean manualRetry,
			UUID retryActorId,
			Instant now,
			Duration leaseDuration,
			UUID retryOperationId,
			Long boundAttemptVersion);

	boolean recordFencedFailure(
			UUID tenantId,
			UUID productId,
			String stockInRequestKey,
			long attemptVersion,
			UUID leaseToken,
			InitialStockStatus nextStatus,
			Instant nextRetryAt,
			String errorCode,
			String errorMessage);

	boolean recordFencedSuccess(
			UUID tenantId,
			UUID productId,
			String stockInRequestKey,
			long attemptVersion,
			UUID leaseToken,
			UUID inventoryVoucherId);

	InitialStockIntentRecord forceReconciledSuccess(
			UUID tenantId,
			UUID productId,
			UUID verifiedVoucherId);

	void recordRetryAudit(
			UUID tenantId,
			UUID productId,
			UUID actorUserId,
			String beforeStatus,
			long beforeAttemptVersion,
			InitialStockIntentRecord afterIntent);

	List<PendingIntentKey> findRecoverableIntents(Instant now, Instant pendingCutoff, int limit);

	enum ClaimStatus {
		CLAIMED,
		ALREADY_SUCCEEDED,
		IN_PROGRESS,
		SKIPPED_FAILED_FOR_SWEEPER,
		BOUND_ATTEMPT_ALREADY_FAILED
	}

	record ClaimLeaseResult(ClaimStatus status, InitialStockIntentRecord intent) {
	}

	record PendingIntentKey(UUID tenantId, UUID productId) {
	}

	record InitialStockIntentRecord(
			UUID productId,
			UUID tenantId,
			InitialStockIntentType intentType,
			String createRequestKey,
			String stockInRequestKey,
			long attemptVersion,
			BigDecimal initialQuantity,
			InitialStockStatus status,
			UUID inventoryVoucherId,
			int attemptCount,
			UUID leaseToken,
			Instant lockedUntil,
			Instant nextRetryAt,
			String lastErrorCode,
			String lastError,
			UUID attemptActorId,
			UUID createdBy,
			Instant createdAt,
			Instant updatedAt) {
	}
}
