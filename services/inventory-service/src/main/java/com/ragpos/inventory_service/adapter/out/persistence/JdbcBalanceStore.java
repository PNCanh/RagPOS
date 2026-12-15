package com.ragpos.inventory_service.adapter.out.persistence;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.OutboxStore;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryException.InitialStockEvidence;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Repository
public class JdbcBalanceStore implements BalanceStore {

	private final JdbcClient jdbc;
	private final OperationRequestSupport operations;
	private final OutboxStore outboxStore;
	private final ActiveCountLockChecker activeCountLocks;
	private final ObjectMapper objectMapper;

	public JdbcBalanceStore(
			JdbcClient jdbc,
			OperationRequestSupport operations,
			OutboxStore outboxStore,
			ActiveCountLockChecker activeCountLocks,
			ObjectMapper objectMapper) {
		this.jdbc = jdbc;
		this.operations = operations;
		this.outboxStore = outboxStore;
		this.activeCountLocks = activeCountLocks;
		this.objectMapper = objectMapper;
	}

	@Override
	public Optional<BalanceRecord> findByProductId(UUID tenantId, UUID productId) {
		return jdbc.sql("""
				SELECT tenant_id, product_id, on_hand_quantity, reserved_quantity, available_quantity,
				       minimum_quantity, version, updated_at
				FROM inventory_balances
				WHERE tenant_id = :tenantId AND product_id = :productId
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query(JdbcBalanceStore::mapBalance)
				.optional();
	}

	@Override
	public Map<UUID, BalanceRecord> findByProductIds(UUID tenantId, Collection<UUID> productIds) {
		if (productIds == null || productIds.isEmpty()) {
			return Collections.emptyMap();
		}
		List<UUID> ids = productIds.stream().distinct().toList();
		List<BalanceRecord> rows = jdbc.sql("""
				SELECT tenant_id, product_id, on_hand_quantity, reserved_quantity, available_quantity,
				       minimum_quantity, version, updated_at
				FROM inventory_balances
				WHERE tenant_id = :tenantId
				  AND product_id IN (:ids)
				""")
				.param("tenantId", tenantId)
				.param("ids", ids)
				.query(JdbcBalanceStore::mapBalance)
				.list();

		Map<UUID, BalanceRecord> map = new LinkedHashMap<>();
		for (BalanceRecord row : rows) {
			map.put(row.productId(), row);
		}
		return map;
	}

	@Override
	@Transactional
	public ZeroBalanceResult initializeZeroBalance(
			UUID tenantId,
			UUID productId,
			String unitCode,
			int quantityScale,
			String requestKey,
			String requestHash,
			String sourceService) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayService(
				tenantId, InventoryOperationType.INIT_ZERO_BALANCE, requestKey, requestHash, sourceService, productId);
		if (!claim.claimed()) {
			return new ZeroBalanceResult(tenantId, productId, "INIT_ZERO_BALANCE", "SUCCEEDED", requestKey, false);
		}

		// Idempotent insert: never overwrites existing S/R/minimum if row already exists (PROD06, P14).
		jdbc.sql("""
				INSERT INTO inventory_balances (
				    tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity
				)
				VALUES (:tenantId, :productId, :unitCode, :quantityScale, 0.000, 0.000)
				ON CONFLICT (tenant_id, product_id) DO NOTHING
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("unitCode", unitCode)
				.param("quantityScale", quantityScale)
				.update();

		String resultJson = objectMapper.writeValueAsString(Map.of(
				"resourceId", productId,
				"tenantId", tenantId,
				"productId", productId,
				"operationType", "INIT_ZERO_BALANCE",
				"status", "SUCCEEDED"));
		operations.markSucceeded(tenantId, claim.operationId(), resultJson);
		return new ZeroBalanceResult(tenantId, productId, "INIT_ZERO_BALANCE", "SUCCEEDED", requestKey, true);
	}

	@Override
	@Transactional
	public PositiveInitResult recordPositiveInitialStock(
			UUID tenantId,
			UUID productId,
			UUID actorUserId,
			BigDecimal quantity,
			String unitCode,
			int quantityScale,
			String requestKey,
			String requestHash,
			String sourceService) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				tenantId, InventoryOperationType.INITIAL_STOCK, requestKey, requestHash, actorUserId, sourceService, productId);
		if (!claim.claimed()) {
			StoredInitResult stored = readStored(claim.existingResultJson(), StoredInitResult.class);
			return new PositiveInitResult(
					tenantId, productId, "INITIAL_STOCK", "SUCCEEDED", requestKey,
					stored.voucherId(), stored.voucherCode(), stored.onHandQuantity(), false);
		}

		jdbc.sql("""
				INSERT INTO inventory_balances (
				    tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity
				)
				VALUES (:tenantId, :productId, :unitCode, :quantityScale, 0.000, 0.000)
				ON CONFLICT (tenant_id, product_id) DO NOTHING
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("unitCode", unitCode)
				.param("quantityScale", quantityScale)
				.update();

		LockedBalance locked = jdbc.sql("""
				SELECT on_hand_quantity, reserved_quantity, minimum_quantity, version
				FROM inventory_balances
				WHERE tenant_id = :tenantId AND product_id = :productId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query((rs, rowNum) -> new LockedBalance(
						rs.getBigDecimal("on_hand_quantity"),
						rs.getBigDecimal("reserved_quantity"),
						rs.getBigDecimal("minimum_quantity"),
						rs.getLong("version")))
				.single();

		Optional<UUID> existingInitialVoucher = jdbc.sql("""
				SELECT voucher_id
				FROM stock_transactions
				WHERE tenant_id = :tenantId
				  AND product_id = :productId
				  AND is_initial_stock = true
				LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query(UUID.class)
				.optional();
		if (existingInitialVoucher.isPresent()) {
			throw InventoryException.initialStockAlreadyRecorded(
					"Sản phẩm đã được ghi nhận tồn ban đầu trước đó.",
					new InitialStockEvidence(
							existingInitialVoucher.get(), tenantId, productId, "INITIAL_STOCK", true));
		}

		// D8-01: Must check active count lock AFTER locking inventory_balances FOR UPDATE
		// and AFTER replay/already-recorded checks so replays succeed safely while active counts reject transiently.
		if (activeCountLocks.isLockedForCount(tenantId, productId)) {
			throw InventoryException.countInProgress(
					"Sản phẩm đang trong phiên kiểm kê, không thể ghi nhận tồn ban đầu lúc này.");
		}

		BigDecimal afterOnHand = locked.onHand().add(quantity);
		if (afterOnHand.compareTo(InventoryRules.MAX_NUMERIC_18_3) > 0) {
			throw InventoryException.badRequest("QUANTITY_OUT_OF_RANGE", "Số dư tồn kho vượt quá giới hạn NUMERIC(18,3).");
		}

		CreatedVoucher voucher = jdbc.sql("""
				INSERT INTO stock_vouchers (
				    tenant_id, voucher_code, voucher_type, reason_code, reason_detail,
				    operation_id, request_key, created_by
				)
				VALUES (
				    :tenantId,
				    'PK-INIT-' || lpad(nextval('stock_voucher_code_seq')::text, 6, '0'),
				    'INITIAL_STOCK',
				    'INITIAL_STOCK',
				    NULL,
				    :operationId,
				    :requestKey,
				    :createdBy
				)
				RETURNING voucher_id, voucher_code
				""")
				.param("tenantId", tenantId)
				.param("operationId", claim.operationId())
				.param("requestKey", requestKey)
				.param("createdBy", actorUserId)
				.query((rs, rowNum) -> new CreatedVoucher(
						rs.getObject("voucher_id", UUID.class),
						rs.getString("voucher_code")))
				.single();

		jdbc.sql("""
				UPDATE inventory_balances
				SET on_hand_quantity = :afterOnHand,
				    version = version + 1,
				    updated_at = now()
				WHERE tenant_id = :tenantId AND product_id = :productId
				""")
				.param("afterOnHand", afterOnHand)
				.param("tenantId", tenantId)
				.param("productId", productId)
				.update();

		try {
			jdbc.sql("""
					INSERT INTO stock_transactions (
					    tenant_id, product_id, movement_type, quantity_delta,
					    on_hand_before, on_hand_after, reserved_before, reserved_after,
					    operation_id, actor_user_id, source_service, reason, occurred_at,
					    voucher_id, is_initial_stock, reason_code
					)
					VALUES (
					    :tenantId, :productId, 'STOCK_IN', :delta,
					    :beforeS, :afterS, :beforeR, :afterR,
					    :operationId, :actorUserId, :sourceService, 'INITIAL_STOCK', now(),
					    :voucherId, true, 'INITIAL_STOCK'
					)
					""")
					.param("tenantId", tenantId)
					.param("productId", productId)
					.param("delta", quantity)
					.param("beforeS", locked.onHand())
					.param("afterS", afterOnHand)
					.param("beforeR", locked.reserved())
					.param("afterR", locked.reserved())
					.param("operationId", claim.operationId())
					.param("actorUserId", actorUserId)
					.param("sourceService", sourceService)
					.param("voucherId", voucher.voucherId())
					.update();
		} catch (DataIntegrityViolationException ex) {
			throw InventoryException.initialStockAlreadyRecorded(
					"Sản phẩm đã được ghi nhận tồn ban đầu trước đó.",
					new InitialStockEvidence(null, tenantId, productId, "INITIAL_STOCK", true));
		}

		outboxStore.enqueue(
				tenantId,
				"INITIAL_STOCK_RECORDED",
				1,
				"PRODUCT_BALANCE",
				productId,
				objectMapper.writeValueAsString(Map.of(
						"tenantId", tenantId,
						"productId", productId,
						"voucherId", voucher.voucherId(),
						"voucherCode", voucher.voucherCode(),
						"quantity", quantity)));

		String resultJson = objectMapper.writeValueAsString(Map.of(
				"resourceId", voucher.voucherId(),
				"voucherId", voucher.voucherId(),
				"voucherCode", voucher.voucherCode(),
				"tenantId", tenantId,
				"productId", productId,
				"operationType", "INITIAL_STOCK",
				"isInitialStock", true,
				"onHandQuantity", afterOnHand,
				"status", "SUCCEEDED"));
		operations.markSucceeded(tenantId, claim.operationId(), resultJson);

		return new PositiveInitResult(
				tenantId, productId, "INITIAL_STOCK", "SUCCEEDED", requestKey,
				voucher.voucherId(), voucher.voucherCode(), afterOnHand, true);
	}

	@Override
	@Transactional
	public ThresholdUpdateResult updateThreshold(
			UUID tenantId,
			UUID productId,
			String unitCode,
			int quantityScale,
			UUID actorUserId,
			BigDecimal newMinimum,
			String requestKey,
			String requestHash) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				tenantId, InventoryOperationType.UPDATE_THRESHOLD, requestKey, requestHash,
				actorUserId, "inventory-service", productId);
		if (!claim.claimed()) {
			return readStored(claim.existingResultJson(), ThresholdUpdateResult.class);
		}

		jdbc.sql("""
				INSERT INTO inventory_balances (
				    tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity
				)
				VALUES (:tenantId, :productId, :unitCode, :quantityScale, 0.000, 0.000)
				ON CONFLICT (tenant_id, product_id) DO NOTHING
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("unitCode", unitCode)
				.param("quantityScale", quantityScale)
				.update();

		LockedBalance locked = jdbc.sql("""
				SELECT on_hand_quantity, reserved_quantity, minimum_quantity, version
				FROM inventory_balances
				WHERE tenant_id = :tenantId AND product_id = :productId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query((rs, rowNum) -> new LockedBalance(
						rs.getBigDecimal("on_hand_quantity"),
						rs.getBigDecimal("reserved_quantity"),
						rs.getBigDecimal("minimum_quantity"),
						rs.getLong("version")))
				.single();

		ThresholdUpdateResult updated = jdbc.sql("""
				UPDATE inventory_balances
				SET minimum_quantity = :newMinimum,
				    version = version + 1,
				    updated_at = now()
				WHERE tenant_id = :tenantId AND product_id = :productId
				RETURNING on_hand_quantity, reserved_quantity, available_quantity, version, updated_at
				""")
				.param("newMinimum", newMinimum)
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query((rs, rowNum) -> new ThresholdUpdateResult(
						tenantId,
						productId,
						locked.minimum(),
						newMinimum,
						rs.getBigDecimal("on_hand_quantity"),
						rs.getBigDecimal("reserved_quantity"),
						rs.getBigDecimal("available_quantity"),
						rs.getLong("version"),
						rs.getTimestamp("updated_at").toInstant()))
				.single();

		jdbc.sql("""
				INSERT INTO inventory_threshold_history (
				    tenant_id, product_id, previous_minimum, new_minimum, changed_by, operation_id
				)
				VALUES (
				    :tenantId, :productId, :previousMinimum, :newMinimum, :changedBy, :operationId
				)
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("previousMinimum", locked.minimum())
				.param("newMinimum", newMinimum)
				.param("changedBy", actorUserId)
				.param("operationId", claim.operationId())
				.update();

		Map<String, Object> opData = new LinkedHashMap<>();
		opData.put("resourceId", productId);
		opData.put("tenantId", tenantId);
		opData.put("productId", productId);
		opData.put("previousMinimum", locked.minimum());
		opData.put("newMinimum", newMinimum);
		opData.put("version", updated.version());
		opData.put("updatedAt", updated.updatedAt());
		operations.markSucceeded(tenantId, claim.operationId(), objectMapper.writeValueAsString(opData));

		return updated;
	}

	@Override
	public Set<UUID> findPendingNegativeAdjustmentProductIds(UUID tenantId, Collection<UUID> productIds) {
		if (tenantId == null || productIds == null || productIds.isEmpty()) {
			return Set.of();
		}
		List<UUID> unique = productIds.stream().filter(Objects::nonNull).distinct().toList();
		if (unique.isEmpty()) {
			return Set.of();
		}
		Set<UUID> result = new java.util.HashSet<>();
		for (int from = 0; from < unique.size(); from += 500) {
			List<UUID> chunk = unique.subList(from, Math.min(unique.size(), from + 500));
			String placeholders = String.join(", ", Collections.nCopies(chunk.size(), "?"));
			String sql = """
					SELECT DISTINCT r.product_id
					FROM stock_adjustment_requests r
					JOIN stock_counts c
					  ON c.tenant_id = r.tenant_id
					 AND c.count_id = r.count_id
					WHERE r.tenant_id = ?
					  AND r.status = 'PENDING'
					  AND c.delta_quantity < 0
					  AND r.product_id IN (%s)
					""".formatted(placeholders);
			List<Object> params = new ArrayList<>(1 + chunk.size());
			params.add(tenantId);
			params.addAll(chunk);
			result.addAll(jdbc.sql(sql)
					.params(params)
					.query((rs, rowNum) -> rs.getObject("product_id", UUID.class))
					.list());
		}
		return Collections.unmodifiableSet(result);
	}

	private <T> T readStored(String json, Class<T> type) {
		if (json == null || json.isBlank()) {
			throw InventoryException.serviceUnavailable("OPERATION_RESULT_MISSING", "Không đọc được kết quả thao tác đã lưu.");
		}
		return objectMapper.readValue(json, type);
	}

	private static BalanceRecord mapBalance(ResultSet rs, int rowNum) throws SQLException {
		return new BalanceRecord(
				rs.getObject("tenant_id", UUID.class),
				rs.getObject("product_id", UUID.class),
				rs.getBigDecimal("on_hand_quantity"),
				rs.getBigDecimal("reserved_quantity"),
				rs.getBigDecimal("available_quantity"),
				rs.getBigDecimal("minimum_quantity"),
				rs.getLong("version"),
				rs.getTimestamp("updated_at").toInstant());
	}

	private record LockedBalance(BigDecimal onHand, BigDecimal reserved, BigDecimal minimum, long version) {
	}

	private record CreatedVoucher(UUID voucherId, String voucherCode) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record StoredInitResult(UUID voucherId, String voucherCode, BigDecimal onHandQuantity) {
	}
}
