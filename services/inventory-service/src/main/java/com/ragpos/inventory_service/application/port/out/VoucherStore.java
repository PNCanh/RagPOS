package com.ragpos.inventory_service.application.port.out;

import com.ragpos.inventory_service.domain.model.StockInReason;
import com.ragpos.inventory_service.domain.model.StockOutReason;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface VoucherStore {

	VoucherResult createStockInVoucher(StockInPersistenceCommand command);

	VoucherResult createStockOutVoucher(StockOutPersistenceCommand command);

	Optional<OriginalTransactionInfo> findTransactionForCompensation(UUID tenantId, UUID transactionId);

	CompensateResult compensateTransaction(CompensatePersistenceCommand command);

	record ValidatedVoucherLine(
			int lineIndex,
			UUID productId,
			String productName,
			String sku,
			String unitCode,
			int quantityScale,
			BigDecimal quantity) {
	}

	record StockInPersistenceCommand(
			UUID tenantId,
			UUID actorUserId,
			String requestKey,
			String requestHash,
			StockInReason reasonCode,
			String reasonDetail,
			String sourceName,
			String note,
			List<ValidatedVoucherLine> lines) {
	}

	record StockOutPersistenceCommand(
			UUID tenantId,
			UUID actorUserId,
			String requestKey,
			String requestHash,
			StockOutReason reasonCode,
			String reasonDetail,
			String note,
			List<ValidatedVoucherLine> lines) {
	}

	record VoucherLineResult(
			UUID transactionId,
			UUID productId,
			String sku,
			String productName,
			String unitCode,
			BigDecimal deltaQuantity,
			BigDecimal beforeOnHand,
			BigDecimal afterOnHand,
			BigDecimal beforeReserved,
			BigDecimal afterReserved,
			BigDecimal afterAvailable) {
	}

	record VoucherResult(
			UUID voucherId,
			String voucherCode,
			String voucherType,
			String reasonCode,
			String reasonDetail,
			String sourceName,
			String note,
			UUID actorUserId,
			Instant createdAt,
			UUID alertId,
			List<VoucherLineResult> lines,
			boolean replayed) {
	}

	record OriginalTransactionInfo(
			UUID transactionId,
			UUID tenantId,
			UUID productId,
			String movementType,
			BigDecimal deltaQuantity,
			String unitCode,
			boolean initialStock,
			UUID compensatedTransactionId) {
	}

	record CompensatePersistenceCommand(
			UUID tenantId,
			UUID actorUserId,
			UUID originalTransactionId,
			String requestKey,
			String requestHash,
			BigDecimal compensationQuantity,
			String reasonCode,
			String reasonDetail) {
	}

	record CompensateResult(
			UUID compensationTransactionId,
			UUID originalTransactionId,
			UUID productId,
			String movementType,
			BigDecimal deltaQuantity,
			BigDecimal beforeOnHand,
			BigDecimal afterOnHand,
			BigDecimal beforeReserved,
			BigDecimal afterReserved,
			BigDecimal afterAvailable,
			String unitCode,
			String reasonCode,
			String reasonDetail,
			Instant createdAt,
			boolean replayed) {
	}
}
