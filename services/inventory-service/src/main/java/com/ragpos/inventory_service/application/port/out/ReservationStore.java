package com.ragpos.inventory_service.application.port.out;

import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient.VerificationOutcome;
import com.ragpos.inventory_service.domain.model.InventoryException.LineError;
import com.ragpos.inventory_service.domain.model.PriceVerificationStatus;
import com.ragpos.inventory_service.domain.model.ReleaseReasonCode;
import com.ragpos.inventory_service.domain.model.ReservationStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface ReservationStore {

	ReserveOperationCheck beginOrReplayReserve(
			UUID tenantId,
			UUID orderId,
			UUID operationId,
			String requestHash,
			String callerService);

	PendingPostCheckRecord holdStockPendingPostCheck(ReserveHoldCommand cmd);

	ReservationResult finalizeVerified(
			UUID tenantId,
			UUID reservationId,
			UUID operationId,
			Instant now);

	void compensatePriceMismatch(
			UUID tenantId,
			UUID reservationId,
			UUID operationId,
			String errorCode,
			String errorMessage,
			Instant now,
			List<LineError> lineErrors);

	void expireDuringPostCheck(
			UUID tenantId,
			UUID reservationId,
			UUID operationId,
			Instant now);

	void releaseStalePendingPostCheck(
			UUID tenantId,
			UUID reservationId,
			UUID operationId,
			Instant now,
			String detail);

	List<PendingPostCheckRecord> findStalePendingPostChecks(Instant createdBefore, int limit);

	ReleaseResult release(ReleaseCommand cmd);

	IssueOutcome issue(IssueCommand cmd);

	List<DueReservationRecord> findDueForReconciliation(Instant now, int limit);

	void expireFromReconciliation(
			UUID tenantId,
			UUID reservationId,
			Instant now,
			String triggerType,
			UUID requestedBy,
			String detail);

	void recordReconciliationUnknown(
			UUID tenantId,
			UUID reservationId,
			String triggerType,
			UUID requestedBy,
			Instant now,
			Instant nextAttemptAt,
			String detail,
			boolean createOverdueAlert);

	void recordReconciliationPaidConfirmed(
			UUID tenantId,
			UUID reservationId,
			String triggerType,
			UUID requestedBy,
			Instant now,
			String detail);

	RecheckStartOutcome beginOrReplayRecheck(
			UUID tenantId,
			UUID reservationId,
			UUID actorUserId,
			String requestKey,
			String requestHash);

	RecheckResult finalizeRecheckOutcome(
			UUID tenantId,
			UUID reservationId,
			UUID actorUserId,
			String requestKey,
			VerificationOutcome outcome,
			Instant now,
			String detail);

	UUID recordLatePaymentAfterRelease(LatePaymentCommand cmd, Instant now);

	Optional<OrderReservationLookupView> findByOrderId(UUID tenantId, UUID orderId);

	ProductReservationsView findActiveProductReservations(UUID tenantId, UUID productId, Instant now);

	ReservationHistoryPage findReservationHistory(
			UUID tenantId,
			Instant from,
			Instant to,
			UUID productId,
			UUID orderId,
			String action,
			int page,
			int size);

	ReconciliationQueuePage findReconciliations(UUID tenantId, int page, int size);

	record ExpectedPriceItem(
			int lineIndex,
			UUID orderItemId,
			UUID productId,
			String unitCode,
			int quantityScale,
			BigDecimal expectedUnitPrice,
			Long expectedProductVersion) {
	}

	record ReserveLineInput(
			int lineIndex,
			UUID orderItemId,
			UUID productId,
			BigDecimal quantity,
			String unitCode,
			int quantityScale,
			BigDecimal expectedUnitPrice,
			Long expectedProductVersion,
			LineError preCheckError) {
	}

	record ReservationItemView(
			UUID reservationItemId,
			UUID orderItemId,
			UUID productId,
			BigDecimal quantity) {
	}

	record ReservationResult(
			UUID reservationId,
			UUID orderId,
			ReservationStatus status,
			PriceVerificationStatus priceVerificationStatus,
			Instant expiresAt,
			List<ReservationItemView> items) {
	}

	sealed interface ReserveOperationCheck
			permits ReserveOperationCheck.Fresh, ReserveOperationCheck.AlreadySucceeded, ReserveOperationCheck.ResumePostCheck {
		record Fresh() implements ReserveOperationCheck {
		}

		record AlreadySucceeded(ReservationResult result) implements ReserveOperationCheck {
		}

		record ResumePostCheck(
				UUID reservationId,
				UUID orderId,
				Instant expiresAt,
				List<ExpectedPriceItem> expectedPrices) implements ReserveOperationCheck {
		}
	}

	record ReserveHoldCommand(
			UUID tenantId,
			UUID orderId,
			UUID operationId,
			String requestHash,
			String callerService,
			List<ReserveLineInput> lines,
			Instant now,
			Instant expiresAt) {
	}

	record PendingPostCheckRecord(
			UUID tenantId,
			UUID reservationId,
			UUID orderId,
			UUID operationId,
			Instant expiresAt,
			Instant createdAt,
			List<ExpectedPriceItem> expectedPrices) {
	}

	record ReleaseCommand(
			UUID tenantId,
			UUID reservationId,
			UUID orderId,
			String requestKey,
			String requestHash,
			String callerService,
			boolean paymentClosedVerified,
			ReleaseReasonCode reasonCode,
			String reasonDetail,
			UUID actorUserId,
			Instant now) {
	}

	record ReleaseResult(
			UUID reservationId,
			ReservationStatus status,
			Instant releasedAt) {
	}

	record IssueLineInput(
			UUID orderItemId,
			UUID productId,
			BigDecimal quantity) {
	}

	record IssueCommand(
			UUID tenantId,
			UUID reservationId,
			UUID orderId,
			UUID operationId,
			String requestHash,
			String callerService,
			UUID paymentId,
			Instant paidAt,
			List<IssueLineInput> items,
			Instant now) {
	}

	record IssueResult(
			UUID stockOperationId,
			UUID reservationId,
			Instant committedAt,
			Map<UUID, UUID> orderItemToSaleTxId) {
	}

	sealed interface IssueOutcome permits IssueOutcome.Committed, IssueOutcome.MismatchRecorded {
		record Committed(IssueResult result) implements IssueOutcome {
		}

		record MismatchRecorded(UUID reconciliationId, UUID reservationId, String message) implements IssueOutcome {
		}
	}

	record DueReservationRecord(
			UUID tenantId,
			UUID reservationId,
			UUID orderId,
			Instant expiresAt,
			Instant lastReconciliationAt,
			Instant nextReconciliationAt,
			int reconciliationAttempts,
			Instant reconciliationAlertedAt,
			Instant createdAt) {
	}

	sealed interface RecheckStartOutcome permits RecheckStartOutcome.AlreadyDecided, RecheckStartOutcome.Proceed {
		record AlreadyDecided(RecheckResult result) implements RecheckStartOutcome {
		}

		record Proceed(UUID orderId) implements RecheckStartOutcome {
		}
	}

	record RecheckResult(
			UUID reconciliationId,
			UUID reservationId,
			UUID orderId,
			ReservationStatus reservationStatus,
			boolean requiresReconciliation,
			String outcome,
			String detail,
			Instant occurredAt) {
	}

	record LatePaymentCommand(
			UUID tenantId,
			UUID reservationId,
			UUID orderId,
			UUID paymentId,
			Instant paidAt,
			String note,
			String callerService) {
	}

	record OrderReservationLookupView(
			UUID reservationId,
			UUID orderId,
			ReservationStatus status,
			PriceVerificationStatus priceVerificationStatus,
			boolean requiresReconciliation,
			Instant expiresAt,
			Instant committedAt,
			Instant releasedAt,
			ReleaseReasonCode releaseReasonCode,
			String releaseReason,
			List<ReservationItemView> items) {
	}

	record ActiveReservationLine(
			UUID reservationId,
			UUID orderId,
			BigDecimal quantity,
			Instant reservedAt,
			Instant expiresAt,
			ReservationStatus status,
			PriceVerificationStatus priceVerificationStatus,
			boolean requiresReconciliation) {
	}

	record ProductReservationsView(
			UUID productId,
			BigDecimal reservedTotal,
			Instant snapshotAt,
			List<ActiveReservationLine> lines) {
	}

	record ReservationHistoryItem(
			UUID historyId,
			UUID reservationId,
			UUID orderId,
			UUID productId,
			String sku,
			String productName,
			String unitCode,
			Integer quantityScale,
			String action,
			BigDecimal quantityDelta,
			BigDecimal reservedBefore,
			BigDecimal reservedAfter,
			UUID actorUserId,
			String sourceService,
			String reason,
			Instant occurredAt) {
	}

	record ReservationHistoryPage(
			List<ReservationHistoryItem> items,
			int page,
			int size,
			long totalElements,
			int totalPages) {
	}

	record ReconciliationItemView(
			UUID reservationId,
			UUID orderId,
			ReservationStatus status,
			PriceVerificationStatus priceVerificationStatus,
			boolean requiresReconciliation,
			Instant expiresAt,
			Instant lastReconciliationAt,
			Instant nextReconciliationAt,
			int reconciliationAttempts,
			Instant reconciliationAlertedAt,
			String lastOutcome,
			String lastDetail,
			Instant lastCheckedAt) {
	}

	record ReconciliationQueuePage(
			List<ReconciliationItemView> items,
			int page,
			int size,
			long totalElements,
			int totalPages) {
	}
}
