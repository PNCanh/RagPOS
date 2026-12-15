package com.ragpos.inventory_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public interface AdjustmentStore {

	AdjustmentDecisionResult approve(
			UUID tenantId,
			UUID actorUserId,
			UUID adjustmentId,
			String requestKey,
			String requestHash);

	AdjustmentDecisionResult reject(
			UUID tenantId,
			UUID actorUserId,
			UUID adjustmentId,
			String decisionReason,
			String requestKey,
			String requestHash);

	AdjustmentDecisionResult withdraw(
			UUID tenantId,
			UUID actorUserId,
			UUID adjustmentId,
			String withdrawReason,
			String requestKey,
			String requestHash);

	record AdjustmentDecisionResult(
			UUID adjustmentId,
			UUID countId,
			UUID productId,
			String status,
			BigDecimal deltaQuantity,
			UUID transactionId,
			BigDecimal onHandBefore,
			BigDecimal onHandAfter,
			BigDecimal reservedAfter,
			String decisionReason,
			String withdrawReason,
			Instant decidedAt,
			Instant withdrawnAt,
			boolean replayed) {
	}
}
