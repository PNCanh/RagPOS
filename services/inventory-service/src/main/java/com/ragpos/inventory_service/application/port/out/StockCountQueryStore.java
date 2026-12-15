package com.ragpos.inventory_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface StockCountQueryStore {

	Optional<CountSessionRow> findSessionById(UUID tenantId, UUID sessionId);

	PagedSessionsResult searchSessions(SessionFilter filter);

	Optional<AdjustmentRow> findAdjustmentById(UUID tenantId, UUID adjustmentId);

	PagedAdjustmentsResult searchAdjustments(AdjustmentFilter filter);

	Map<UUID, Instant> findActiveCountExpiries(UUID tenantId, Collection<UUID> productIds);

	record SessionFilter(
			UUID tenantId,
			UUID countedBy,
			UUID productId,
			String status,
			int page,
			int size) {
	}

	record AdjustmentFilter(
			UUID tenantId,
			UUID requestedBy,
			String status,
			UUID productId,
			int page,
			int size) {
	}

	record PagedSessionsResult(
			List<CountSessionRow> items,
			int page,
			int size,
			long totalElements,
			int totalPages) {
	}

	record PagedAdjustmentsResult(
			List<AdjustmentRow> items,
			int page,
			int size,
			long totalElements,
			int totalPages) {
	}

	/**
	 * Raw session row from stock_count_sessions without exposing cutoff_on_hand for blind counts (SC08, SC09).
	 * Stock-count fields are populated only when status == COMPLETED.
	 */
	record CountSessionRow(
			UUID sessionId,
			UUID productId,
			String status,
			Instant openedAt,
			Instant expiresAt,
			int extensionCount,
			int maxExtensions,
			UUID countedBy,
			UUID recountOfAdjustmentId,
			UUID recountOfCountId,
			UUID sourceIncidentId,
			Instant closedAt,
			String closedReason,
			UUID closedBy,
			UUID countId,
			BigDecimal systemQuantity,
			BigDecimal actualQuantity,
			BigDecimal deltaQuantity,
			String reasonCode,
			String note,
			Instant countedAt,
			UUID adjustmentId,
			String adjustmentStatus) {
	}

	record AdjustmentRow(
			UUID adjustmentId,
			UUID countId,
			UUID sessionId,
			UUID productId,
			String status,
			UUID requestedBy,
			UUID decidedBy,
			String decisionReason,
			String withdrawReason,
			UUID approvedLedgerTxId,
			Instant decidedAt,
			Instant withdrawnAt,
			Instant createdAt,
			BigDecimal systemQuantity,
			BigDecimal actualQuantity,
			BigDecimal deltaQuantity,
			String reasonCode,
			String note,
			Instant countedAt,
			UUID recountOfAdjustmentId,
			UUID recountOfCountId,
			UUID sourceIncidentId,
			BigDecimal currentOnHand,
			BigDecimal currentReserved) {
	}
}
