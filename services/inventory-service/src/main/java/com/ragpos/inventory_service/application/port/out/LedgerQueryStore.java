package com.ragpos.inventory_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LedgerQueryStore {

	PagedLedgerResult findTransactions(LedgerFilter filter);

	Optional<LedgerTransactionRow> findById(UUID tenantId, UUID transactionId);

	record LedgerFilter(
			UUID tenantId,
			UUID productId,
			String movementType,
			UUID actorUserId,
			UUID voucherId,
			String voucherCode,
			UUID orderId,
			Instant from,
			Instant to,
			int page,
			int size) {
		public LedgerFilter(
				UUID tenantId,
				UUID productId,
				String movementType,
				UUID actorUserId,
				UUID voucherId,
				UUID orderId,
				Instant from,
				Instant to,
				int page,
				int size) {
			this(tenantId, productId, movementType, actorUserId, voucherId, null, orderId, from, to, page, size);
		}
	}

	record LedgerTransactionRow(
			UUID transactionId,
			UUID tenantId,
			UUID productId,
			String movementType,
			BigDecimal deltaQuantity,
			BigDecimal beforeOnHand,
			BigDecimal afterOnHand,
			BigDecimal beforeReserved,
			BigDecimal afterReserved,
			String unitCode,
			int quantityScale,
			UUID voucherId,
			String voucherCode,
			String voucherType,
			String sourceName,
			String note,
			boolean isInitialStock,
			String reasonCode,
			String reasonDetail,
			UUID compensatesTransactionId,
			UUID compensatedByTransactionId,
			UUID referenceId,
			String referenceType,
			UUID actorUserId,
			String sourceService,
			Instant createdAt) {
		public LedgerTransactionRow(
				UUID transactionId,
				UUID tenantId,
				UUID productId,
				String movementType,
				BigDecimal deltaQuantity,
				BigDecimal beforeOnHand,
				BigDecimal afterOnHand,
				BigDecimal beforeReserved,
				BigDecimal afterReserved,
				String unitCode,
				int quantityScale,
				UUID voucherId,
				String voucherCode,
				String voucherType,
				String sourceName,
				String note,
				boolean isInitialStock,
				String reasonCode,
				String reasonDetail,
				UUID compensatesTransactionId,
				UUID compensatedByTransactionId,
				UUID referenceId,
				String referenceType,
				UUID actorUserId,
				Instant createdAt) {
			this(transactionId, tenantId, productId, movementType, deltaQuantity, beforeOnHand, afterOnHand,
					beforeReserved, afterReserved, unitCode, quantityScale, voucherId, voucherCode, voucherType,
					sourceName, note, isInitialStock, reasonCode, reasonDetail, compensatesTransactionId,
					compensatedByTransactionId, referenceId, referenceType, actorUserId, null, createdAt);
		}

		public LedgerTransactionRow(
				UUID transactionId,
				UUID tenantId,
				UUID productId,
				String movementType,
				BigDecimal deltaQuantity,
				BigDecimal beforeOnHand,
				BigDecimal afterOnHand,
				BigDecimal beforeReserved,
				BigDecimal afterReserved,
				String unitCode,
				UUID voucherId,
				String voucherCode,
				String voucherType,
				String sourceName,
				String note,
				boolean isInitialStock,
				String reasonCode,
				String reasonDetail,
				UUID compensatesTransactionId,
				UUID compensatedByTransactionId,
				UUID referenceId,
				String referenceType,
				UUID actorUserId,
				Instant createdAt) {
			this(transactionId, tenantId, productId, movementType, deltaQuantity, beforeOnHand, afterOnHand,
					beforeReserved, afterReserved, unitCode, 0, voucherId, voucherCode, voucherType, sourceName,
					note, isInitialStock, reasonCode, reasonDetail, compensatesTransactionId,
					compensatedByTransactionId, referenceId, referenceType, actorUserId, null, createdAt);
		}
	}

	record PagedLedgerResult(
			List<LedgerTransactionRow> items,
			int page,
			int size,
			long totalElements,
			int totalPages) {
	}
}
