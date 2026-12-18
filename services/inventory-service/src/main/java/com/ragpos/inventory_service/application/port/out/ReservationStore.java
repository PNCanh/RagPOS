package com.ragpos.inventory_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Stock holds of the Sales ⇄ Inventory contract (stock_reservations, stock_reservation_items, reservation_history).
 * Every mutating method runs in one local transaction together with balance, ledger and operation_requests writes.
 */
public interface ReservationStore {

	String STATUS_ACTIVE = "ACTIVE";
	String STATUS_COMMITTED = "COMMITTED";
	String STATUS_RELEASED = "RELEASED";
	String STATUS_EXPIRED = "EXPIRED";

	/** Lines are validated and normalized by the caller: non-null ids, unique products/items, quantity > 0. */
	ReservationView reserve(ReserveCommand cmd);

	Optional<ReservationView> find(UUID tenantId, UUID reservationId);

	ReservationView release(UUID tenantId, UUID reservationId, String reason, UUID actorUserId, String sourceService);

	ReservationView guarantee(GuaranteeCommand cmd);

	CommitResult commit(CommitCommand cmd);

	/** ACTIVE, overdue, not flagged for reconciliation or protected by cash; least recently checked first. */
	List<ExpiryCandidate> findExpiryCandidates(int limit);

	/** Re-checks the hold under its row lock and expires it; false when it is no longer eligible. */
	boolean expireIfDue(ExpiryCandidate candidate);

	/** Records that the hold was checked and kept; optionally flags it for manual reconciliation. */
	void markChecked(UUID tenantId, UUID reservationId, boolean requiresReconciliation);

	record ReservationLine(UUID orderItemId, UUID productId, BigDecimal quantity) {
	}

	record ReserveCommand(
			UUID tenantId,
			UUID actorUserId,
			String sourceService,
			String requestKey,
			UUID orderId,
			List<ReservationLine> lines,
			int holdMinutes) {
	}

	record GuaranteeCommand(
			UUID tenantId,
			UUID actorUserId,
			String sourceService,
			UUID reservationId,
			UUID orderId,
			UUID operationId) {
	}

	record CommitCommand(
			UUID tenantId,
			UUID actorUserId,
			String sourceService,
			UUID reservationId,
			UUID orderId) {
	}

	record ReservationView(
			UUID reservationId,
			UUID orderId,
			String status,
			Instant expiresAt,
			boolean guaranteed,
			boolean requiresReconciliation,
			Instant createdAt,
			Instant committedAt,
			Instant releasedAt,
			String releaseReason,
			List<ReservationLine> lines) {
	}

	record CommitLine(UUID orderItemId, UUID productId, UUID transactionId) {
	}

	record CommitResult(UUID reservationId, UUID orderId, UUID stockOperationId, List<CommitLine> lines) {
	}

	record ExpiryCandidate(UUID tenantId, UUID reservationId, UUID orderId, Instant qrGuaranteeVersion) {
		public ExpiryCandidate(UUID tenantId, UUID reservationId, UUID orderId) {
			this(tenantId, reservationId, orderId, null);
		}
	}
}
