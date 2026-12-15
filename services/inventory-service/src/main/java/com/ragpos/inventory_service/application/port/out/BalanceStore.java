package com.ragpos.inventory_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface BalanceStore {

	Optional<BalanceRecord> findByProductId(UUID tenantId, UUID productId);

	Map<UUID, BalanceRecord> findByProductIds(UUID tenantId, Collection<UUID> productIds);

	default Set<UUID> findPendingNegativeAdjustmentProductIds(UUID tenantId, Collection<UUID> productIds) {
		return Set.of();
	}

	ZeroBalanceResult initializeZeroBalance(
			UUID tenantId,
			UUID productId,
			String unitCode,
			int quantityScale,
			String requestKey,
			String requestHash,
			String sourceService);

	PositiveInitResult recordPositiveInitialStock(
			UUID tenantId,
			UUID productId,
			UUID actorUserId,
			BigDecimal quantity,
			String unitCode,
			int quantityScale,
			String requestKey,
			String requestHash,
			String sourceService);

	ThresholdUpdateResult updateThreshold(
			UUID tenantId,
			UUID productId,
			String unitCode,
			int quantityScale,
			UUID actorUserId,
			BigDecimal newMinimum,
			String requestKey,
			String requestHash);

	record BalanceRecord(
			UUID tenantId,
			UUID productId,
			BigDecimal onHandQuantity,
			BigDecimal reservedQuantity,
			BigDecimal availableQuantity,
			BigDecimal minimumQuantity,
			long version,
			Instant updatedAt) {
	}

	record ZeroBalanceResult(
			UUID tenantId,
			UUID productId,
			String operationType,
			String status,
			String requestKey,
			boolean newlyInitialized) {
	}

	record PositiveInitResult(
			UUID tenantId,
			UUID productId,
			String operationType,
			String status,
			String requestKey,
			UUID voucherId,
			String voucherCode,
			BigDecimal onHandQuantity,
			boolean newlyRecorded) {
	}

	record ThresholdUpdateResult(
			UUID tenantId,
			UUID productId,
			BigDecimal previousMinimum,
			BigDecimal newMinimum,
			BigDecimal onHandQuantity,
			BigDecimal reservedQuantity,
			BigDecimal availableQuantity,
			long version,
			Instant updatedAt) {
		public ThresholdUpdateResult(
				UUID tenantId,
				UUID productId,
				BigDecimal previousMinimum,
				BigDecimal newMinimum,
				long version,
				Instant updatedAt) {
			this(tenantId, productId, previousMinimum, newMinimum, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, version, updatedAt);
		}
	}
}
