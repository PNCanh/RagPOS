package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.AlertStore;
import com.ragpos.inventory_service.application.port.out.OutboxStore;
import com.ragpos.inventory_service.application.port.out.VoucherStore;
import com.ragpos.inventory_service.domain.model.InventoryAlertType;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryException.LineError;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Repository
public class JdbcVoucherStore implements VoucherStore {

	private static final String SOURCE_SERVICE = "inventory-service";

	private final JdbcClient jdbc;
	private final OperationRequestSupport operations;
	private final ActiveCountLockChecker activeCountLocks;
	private final AlertStore alertStore;
	private final OutboxStore outboxStore;
	private final ObjectMapper objectMapper;

	public JdbcVoucherStore(
			JdbcClient jdbc,
			OperationRequestSupport operations,
			ActiveCountLockChecker activeCountLocks,
			AlertStore alertStore,
			OutboxStore outboxStore,
			ObjectMapper objectMapper) {
		this.jdbc = jdbc;
		this.operations = operations;
		this.activeCountLocks = activeCountLocks;
		this.alertStore = alertStore;
		this.outboxStore = outboxStore;
		this.objectMapper = objectMapper;
	}

	@Override
	@Transactional
	public VoucherResult createStockInVoucher(StockInPersistenceCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				cmd.tenantId(), InventoryOperationType.STOCK_IN, cmd.requestKey(), cmd.requestHash(),
				cmd.actorUserId(), SOURCE_SERVICE, null);
		if (!claim.claimed()) {
			VoucherResult stored = readStored(claim.existingResultJson(), VoucherResult.class);
			return withReplayed(stored, true);
		}

		List<ValidatedVoucherLine> linesSorted = cmd.lines().stream()
				.sorted(java.util.Comparator.comparing(ValidatedVoucherLine::productId))
				.toList();
		List<UUID> sortedProductIds = linesSorted.stream().map(ValidatedVoucherLine::productId).toList();

		for (ValidatedVoucherLine line : linesSorted) {
			jdbc.sql("""
					INSERT INTO inventory_balances (
					    tenant_id, product_id, unit_code, quantity_scale, on_hand_quantity, reserved_quantity
					)
					VALUES (:tenantId, :productId, :unitCode, :quantityScale, 0.000, 0.000)
					ON CONFLICT (tenant_id, product_id) DO NOTHING
					""")
					.param("tenantId", cmd.tenantId())
					.param("productId", line.productId())
					.param("unitCode", line.unitCode())
					.param("quantityScale", line.quantityScale())
					.update();
		}

		// Lock balances in deterministic order BEFORE checking active count locks to prevent open-vs-voucher TOCTOU.
		Map<UUID, LockedBalance> lockedMap = lockBalancesOrdered(cmd.tenantId(), sortedProductIds);

		Set<UUID> lockedForCount = activeCountLocks.findActiveCountProductIds(cmd.tenantId(), sortedProductIds);
		if (!lockedForCount.isEmpty()) {
			List<LineError> countErrors = cmd.lines().stream()
					.filter(l -> lockedForCount.contains(l.productId()))
					.map(l -> new LineError(l.lineIndex(), l.productId(), "PRODUCT_COUNT_IN_PROGRESS",
							"Sản phẩm đang được kiểm kê, không thể nhập kho.", null))
					.toList();
			throw InventoryException.conflictLines(
					"VOUCHER_VALIDATION_FAILED", "Một hoặc nhiều sản phẩm đang trong phiên kiểm kê.", countErrors);
		}

		List<LineError> rangeErrors = new ArrayList<>();
		for (ValidatedVoucherLine line : cmd.lines()) {
			LockedBalance bal = lockedMap.get(line.productId());
			BigDecimal afterOnHand = bal.onHand().add(line.quantity());
			if (afterOnHand.compareTo(InventoryRules.MAX_NUMERIC_18_3) > 0) {
				rangeErrors.add(new LineError(
						line.lineIndex(), line.productId(), "QUANTITY_OUT_OF_RANGE",
						"Số dư sau nhập vượt quá giới hạn lưu trữ NUMERIC(18,3).",
						InventoryRules.availableQuantity(bal.onHand(), bal.reserved())));
			}
		}
		if (!rangeErrors.isEmpty()) {
			throw InventoryException.unprocessableLines(
					"VOUCHER_VALIDATION_FAILED", "Một hoặc nhiều dòng vượt quá giới hạn số dư kho.", rangeErrors);
		}

		CreatedVoucher voucher = jdbc.sql("""
				INSERT INTO stock_vouchers (
				    tenant_id, voucher_code, voucher_type, reason_code, reason_detail,
				    source_name, note, operation_id, request_key, created_by
				)
				VALUES (
				    :tenantId,
				    'PK-IN-' || lpad(nextval('stock_voucher_code_seq')::text, 6, '0'),
				    'STOCK_IN',
				    :reasonCode,
				    :reasonDetail,
				    :sourceName,
				    :note,
				    :operationId,
				    :requestKey,
				    :createdBy
				)
				RETURNING voucher_id, voucher_code, created_at
				""")
				.param("tenantId", cmd.tenantId())
				.param("reasonCode", cmd.reasonCode().name())
				.param("reasonDetail", cmd.reasonDetail())
				.param("sourceName", cmd.sourceName())
				.param("note", cmd.note())
				.param("operationId", claim.operationId())
				.param("requestKey", cmd.requestKey())
				.param("createdBy", cmd.actorUserId())
				.query((rs, rowNum) -> new CreatedVoucher(
						rs.getObject("voucher_id", UUID.class),
						rs.getString("voucher_code"),
						rs.getTimestamp("created_at").toInstant()))
				.single();

		String reasonText = cmd.reasonDetail() != null ? cmd.reasonDetail() : cmd.reasonCode().name();
		List<VoucherLineResult> lineResults = new ArrayList<>(cmd.lines().size());
		for (ValidatedVoucherLine line : cmd.lines()) {
			LockedBalance bal = lockedMap.get(line.productId());
			BigDecimal beforeS = bal.onHand();
			BigDecimal beforeR = bal.reserved();
			BigDecimal afterS = beforeS.add(line.quantity());
			BigDecimal afterA = afterS.subtract(beforeR);

			jdbc.sql("""
					UPDATE inventory_balances
					SET on_hand_quantity = :afterS,
					    version = version + 1,
					    updated_at = now()
					WHERE tenant_id = :tenantId AND product_id = :productId
					""")
					.param("afterS", afterS)
					.param("tenantId", cmd.tenantId())
					.param("productId", line.productId())
					.update();

			UUID txId = jdbc.sql("""
					INSERT INTO stock_transactions (
					    tenant_id, product_id, movement_type, quantity_delta,
					    on_hand_before, on_hand_after, reserved_before, reserved_after,
					    operation_id, actor_user_id, source_service, reason, occurred_at,
					    voucher_id, is_initial_stock, reason_code, reason_detail
					)
					VALUES (
					    :tenantId, :productId, 'STOCK_IN', :delta,
					    :beforeS, :afterS, :beforeR, :afterR,
					    :operationId, :actorUserId, :sourceService, :reason, now(),
					    :voucherId, false, :reasonCode, :reasonDetail
					)
					RETURNING transaction_id
					""")
					.param("tenantId", cmd.tenantId())
					.param("productId", line.productId())
					.param("delta", line.quantity())
					.param("beforeS", beforeS)
					.param("afterS", afterS)
					.param("beforeR", beforeR)
					.param("afterR", beforeR)
					.param("operationId", claim.operationId())
					.param("actorUserId", cmd.actorUserId())
					.param("sourceService", SOURCE_SERVICE)
					.param("reason", reasonText)
					.param("voucherId", voucher.voucherId())
					.param("reasonCode", cmd.reasonCode().name())
					.param("reasonDetail", cmd.reasonDetail())
					.query(UUID.class)
					.single();

			lineResults.add(new VoucherLineResult(
					txId, line.productId(), line.sku(), line.productName(), line.unitCode(),
					line.quantity(), beforeS, afterS, beforeR, beforeR, afterA));
		}

		outboxStore.enqueue(
				cmd.tenantId(),
				"STOCK_BALANCE_CHANGED",
				1,
				"STOCK_VOUCHER",
				voucher.voucherId(),
				objectMapper.writeValueAsString(Map.of(
						"tenantId", cmd.tenantId(),
						"voucherId", voucher.voucherId(),
						"voucherType", "STOCK_IN",
						"lineCount", lineResults.size())));

		VoucherResult result = new VoucherResult(
				voucher.voucherId(), voucher.voucherCode(), "STOCK_IN",
				cmd.reasonCode().name(), cmd.reasonDetail(), cmd.sourceName(), cmd.note(),
				cmd.actorUserId(), voucher.createdAt(), null, lineResults, false);
		operations.markSucceeded(cmd.tenantId(), claim.operationId(), objectMapper.writeValueAsString(result));
		return result;
	}

	@Override
	@Transactional
	public VoucherResult createStockOutVoucher(StockOutPersistenceCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				cmd.tenantId(), InventoryOperationType.STOCK_OUT, cmd.requestKey(), cmd.requestHash(),
				cmd.actorUserId(), SOURCE_SERVICE, null);
		if (!claim.claimed()) {
			VoucherResult stored = readStored(claim.existingResultJson(), VoucherResult.class);
			return withReplayed(stored, true);
		}

		List<UUID> sortedProductIds = cmd.lines().stream()
				.map(ValidatedVoucherLine::productId)
				.sorted()
				.toList();

		Map<UUID, LockedBalance> lockedMap = lockBalancesOrdered(cmd.tenantId(), sortedProductIds);
		Set<UUID> lockedForCount = activeCountLocks.findActiveCountProductIds(cmd.tenantId(), sortedProductIds);

		List<LineError> lineErrors = new ArrayList<>();
		for (ValidatedVoucherLine line : cmd.lines()) {
			if (lockedForCount.contains(line.productId())) {
				lineErrors.add(new LineError(
						line.lineIndex(), line.productId(), "PRODUCT_COUNT_IN_PROGRESS",
						"Sản phẩm đang được kiểm kê, không thể xuất kho.", null));
				continue;
			}
			LockedBalance bal = lockedMap.get(line.productId());
			BigDecimal available = bal == null
					? BigDecimal.ZERO
					: InventoryRules.availableQuantity(bal.onHand(), bal.reserved());
			if (available.compareTo(line.quantity()) < 0) {
				lineErrors.add(new LineError(
						line.lineIndex(), line.productId(), "INSUFFICIENT_AVAILABLE_STOCK",
						"Số lượng khả dụng không đủ (" + available.toPlainString() + " < " + line.quantity().toPlainString() + ").",
						available));
			}
		}
		if (!lineErrors.isEmpty()) {
			throw InventoryException.conflictLines(
					"VOUCHER_VALIDATION_FAILED",
					"Một hoặc nhiều dòng không đủ điều kiện xuất kho.",
					lineErrors);
		}

		CreatedVoucher voucher = jdbc.sql("""
				INSERT INTO stock_vouchers (
				    tenant_id, voucher_code, voucher_type, reason_code, reason_detail,
				    source_name, note, operation_id, request_key, created_by
				)
				VALUES (
				    :tenantId,
				    'PK-OUT-' || lpad(nextval('stock_voucher_code_seq')::text, 6, '0'),
				    'STOCK_OUT',
				    :reasonCode,
				    :reasonDetail,
				    NULL,
				    :note,
				    :operationId,
				    :requestKey,
				    :createdBy
				)
				RETURNING voucher_id, voucher_code, created_at
				""")
				.param("tenantId", cmd.tenantId())
				.param("reasonCode", cmd.reasonCode().name())
				.param("reasonDetail", cmd.reasonDetail())
				.param("note", cmd.note())
				.param("operationId", claim.operationId())
				.param("requestKey", cmd.requestKey())
				.param("createdBy", cmd.actorUserId())
				.query((rs, rowNum) -> new CreatedVoucher(
						rs.getObject("voucher_id", UUID.class),
						rs.getString("voucher_code"),
						rs.getTimestamp("created_at").toInstant()))
				.single();

		String reasonText = cmd.reasonDetail() != null ? cmd.reasonDetail() : cmd.reasonCode().name();
		List<VoucherLineResult> lineResults = new ArrayList<>(cmd.lines().size());
		List<Map<String, Object>> alertLines = new ArrayList<>(cmd.lines().size());

		for (ValidatedVoucherLine line : cmd.lines()) {
			LockedBalance bal = lockedMap.get(line.productId());
			BigDecimal beforeS = bal.onHand();
			BigDecimal beforeR = bal.reserved();
			BigDecimal beforeA = beforeS.subtract(beforeR);
			BigDecimal afterS = beforeS.subtract(line.quantity());
			BigDecimal afterA = afterS.subtract(beforeR);
			BigDecimal delta = line.quantity().negate();

			jdbc.sql("""
					UPDATE inventory_balances
					SET on_hand_quantity = :afterS,
					    version = version + 1,
					    updated_at = now()
					WHERE tenant_id = :tenantId AND product_id = :productId
					""")
					.param("afterS", afterS)
					.param("tenantId", cmd.tenantId())
					.param("productId", line.productId())
					.update();

			UUID txId = jdbc.sql("""
					INSERT INTO stock_transactions (
					    tenant_id, product_id, movement_type, quantity_delta,
					    on_hand_before, on_hand_after, reserved_before, reserved_after,
					    operation_id, actor_user_id, source_service, reason, occurred_at,
					    voucher_id, is_initial_stock, reason_code, reason_detail
					)
					VALUES (
					    :tenantId, :productId, 'STOCK_OUT', :delta,
					    :beforeS, :afterS, :beforeR, :afterR,
					    :operationId, :actorUserId, :sourceService, :reason, now(),
					    :voucherId, false, :reasonCode, :reasonDetail
					)
					RETURNING transaction_id
					""")
					.param("tenantId", cmd.tenantId())
					.param("productId", line.productId())
					.param("delta", delta)
					.param("beforeS", beforeS)
					.param("afterS", afterS)
					.param("beforeR", beforeR)
					.param("afterR", beforeR)
					.param("operationId", claim.operationId())
					.param("actorUserId", cmd.actorUserId())
					.param("sourceService", SOURCE_SERVICE)
					.param("reason", reasonText)
					.param("voucherId", voucher.voucherId())
					.param("reasonCode", cmd.reasonCode().name())
					.param("reasonDetail", cmd.reasonDetail())
					.query(UUID.class)
					.single();

			lineResults.add(new VoucherLineResult(
					txId, line.productId(), line.sku(), line.productName(), line.unitCode(),
					delta, beforeS, afterS, beforeR, beforeR, afterA));

			Map<String, Object> alertLine = new LinkedHashMap<>();
			alertLine.put("productId", line.productId());
			alertLine.put("sku", line.sku());
			alertLine.put("productName", line.productName());
			alertLine.put("unitCode", line.unitCode());
			alertLine.put("quantity", line.quantity());
			alertLines.add(alertLine);

			if (bal.minimum() != null && bal.minimum().compareTo(BigDecimal.ZERO) > 0
					&& beforeA.compareTo(bal.minimum()) >= 0
					&& afterA.compareTo(bal.minimum()) < 0) {
				outboxStore.enqueue(
						cmd.tenantId(),
						"LOW_STOCK_REACHED",
						1,
						"PRODUCT_BALANCE",
						line.productId(),
						objectMapper.writeValueAsString(Map.of(
								"tenantId", cmd.tenantId(),
								"productId", line.productId(),
								"availableQuantity", afterA,
								"minimumQuantity", bal.minimum())));
			}
		}

		UUID alertId = null;
		if (cmd.reasonCode().triggersOwnerAlert()) {
			Map<String, Object> summary = new LinkedHashMap<>();
			summary.put("voucherId", voucher.voucherId());
			summary.put("voucherCode", voucher.voucherCode());
			summary.put("reasonCode", cmd.reasonCode().name());
			summary.put("reasonDetail", cmd.reasonDetail());
			summary.put("actorUserId", cmd.actorUserId());
			summary.put("occurredAt", voucher.createdAt());
			summary.put("lines", alertLines);

			alertId = alertStore.createDamageLossAlert(
					cmd.tenantId(),
					InventoryAlertType.DAMAGE_LOSS_STOCK_OUT,
					voucher.voucherId(),
					claim.operationId(),
					cmd.actorUserId(),
					cmd.reasonCode(),
					objectMapper.writeValueAsString(summary));

			outboxStore.enqueue(
					cmd.tenantId(),
					"DAMAGE_LOSS_STOCK_OUT_ALERT",
					1,
					"INVENTORY_ALERT",
					alertId,
					objectMapper.writeValueAsString(Map.of(
							"tenantId", cmd.tenantId(),
							"alertId", alertId,
							"voucherId", voucher.voucherId(),
							"reasonCode", cmd.reasonCode().name())));
		}

		outboxStore.enqueue(
				cmd.tenantId(),
				"STOCK_BALANCE_CHANGED",
				1,
				"STOCK_VOUCHER",
				voucher.voucherId(),
				objectMapper.writeValueAsString(Map.of(
						"tenantId", cmd.tenantId(),
						"voucherId", voucher.voucherId(),
						"voucherType", "STOCK_OUT",
						"lineCount", lineResults.size())));

		VoucherResult result = new VoucherResult(
				voucher.voucherId(), voucher.voucherCode(), "STOCK_OUT",
				cmd.reasonCode().name(), cmd.reasonDetail(), null, cmd.note(),
				cmd.actorUserId(), voucher.createdAt(), alertId, lineResults, false);
		operations.markSucceeded(cmd.tenantId(), claim.operationId(), objectMapper.writeValueAsString(result));
		return result;
	}

	@Override
	public Optional<OriginalTransactionInfo> findTransactionForCompensation(UUID tenantId, UUID transactionId) {
		return jdbc.sql("""
				SELECT t.transaction_id, t.tenant_id, t.product_id, t.movement_type, t.quantity_delta,
				       b.unit_code, t.is_initial_stock, t.compensated_transaction_id
				FROM stock_transactions t
				JOIN inventory_balances b ON b.tenant_id = t.tenant_id AND b.product_id = t.product_id
				WHERE t.tenant_id = :tenantId AND t.transaction_id = :txId
				""")
				.param("tenantId", tenantId)
				.param("txId", transactionId)
				.query((rs, rowNum) -> new OriginalTransactionInfo(
						rs.getObject("transaction_id", UUID.class),
						rs.getObject("tenant_id", UUID.class),
						rs.getObject("product_id", UUID.class),
						rs.getString("movement_type"),
						rs.getBigDecimal("quantity_delta"),
						rs.getString("unit_code"),
						rs.getBoolean("is_initial_stock"),
						rs.getObject("compensated_transaction_id", UUID.class)))
				.optional();
	}

	@Override
	@Transactional
	public CompensateResult compensateTransaction(CompensatePersistenceCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				cmd.tenantId(), InventoryOperationType.COMPENSATE_STOCK, cmd.requestKey(), cmd.requestHash(),
				cmd.actorUserId(), SOURCE_SERVICE, cmd.originalTransactionId());
		if (!claim.claimed()) {
			CompensateResult stored = readStored(claim.existingResultJson(), CompensateResult.class);
			return new CompensateResult(
					stored.compensationTransactionId(), stored.originalTransactionId(), stored.productId(),
					stored.movementType(), stored.deltaQuantity(), stored.beforeOnHand(), stored.afterOnHand(),
					stored.beforeReserved(), stored.afterReserved(), stored.afterAvailable(),
					stored.unitCode(), stored.reasonCode(), stored.reasonDetail(), stored.createdAt(), true);
		}

		OriginalTransactionInfo original = findTransactionForCompensation(cmd.tenantId(), cmd.originalTransactionId())
				.orElseThrow(() -> InventoryException.notFound("TRANSACTION_NOT_FOUND", "Không tìm thấy giao dịch gốc trong hộ kinh doanh."));

		validateCompensableOriginal(original, cmd.compensationQuantity());

		LockedBalance bal = jdbc.sql("""
				SELECT on_hand_quantity, reserved_quantity, minimum_quantity, version
				FROM inventory_balances
				WHERE tenant_id = :tenantId AND product_id = :productId
				FOR UPDATE
				""")
				.param("tenantId", cmd.tenantId())
				.param("productId", original.productId())
				.query((rs, rowNum) -> new LockedBalance(
						rs.getBigDecimal("on_hand_quantity"),
						rs.getBigDecimal("reserved_quantity"),
						rs.getBigDecimal("minimum_quantity"),
						rs.getLong("version")))
				.optional()
				.orElseThrow(() -> InventoryException.conflict("BALANCE_NOT_FOUND", "Không tìm thấy số dư tồn kho của sản phẩm."));

		if (activeCountLocks.isLockedForCount(cmd.tenantId(), original.productId())) {
			throw InventoryException.conflict(
					"PRODUCT_COUNT_IN_PROGRESS", "Sản phẩm đang được kiểm kê, không thể tạo giao dịch bù.");
		}

		Boolean alreadyCompensated = jdbc.sql("""
				SELECT EXISTS (
				    SELECT 1 FROM stock_transactions
				    WHERE tenant_id = :tenantId AND compensated_transaction_id = :origTxId
				)
				""")
				.param("tenantId", cmd.tenantId())
				.param("origTxId", cmd.originalTransactionId())
				.query(Boolean.class)
				.single();
		if (Boolean.TRUE.equals(alreadyCompensated)) {
			throw InventoryException.conflict(
					"TRANSACTION_ALREADY_COMPENSATED",
					"Giao dịch gốc này đã được bù thành công trước đó; mỗi dòng chỉ được bù tối đa một lần.");
		}

		boolean compensatingStockIn = "STOCK_IN".equals(original.movementType());
		String compensationMovement = compensatingStockIn ? "STOCK_OUT" : "STOCK_IN";
		BigDecimal delta = compensatingStockIn ? cmd.compensationQuantity().negate() : cmd.compensationQuantity();
		BigDecimal beforeS = bal.onHand();
		BigDecimal beforeR = bal.reserved();
		BigDecimal beforeA = beforeS.subtract(beforeR);
		BigDecimal afterS = beforeS.add(delta);
		BigDecimal afterA = afterS.subtract(beforeR);

		if (compensatingStockIn && beforeA.compareTo(cmd.compensationQuantity()) < 0) {
			throw InventoryException.conflict(
					"INSUFFICIENT_AVAILABLE_STOCK",
					"Số lượng khả dụng hiện tại (" + beforeA.toPlainString() + ") không đủ để bù giảm " + cmd.compensationQuantity().toPlainString() + ".");
		}
		if (!compensatingStockIn && afterS.compareTo(InventoryRules.MAX_NUMERIC_18_3) > 0) {
			throw InventoryException.badRequest(
					"QUANTITY_OUT_OF_RANGE", "Số dư sau bù vượt quá giới hạn lưu trữ NUMERIC(18,3).");
		}

		jdbc.sql("""
				UPDATE inventory_balances
				SET on_hand_quantity = :afterS,
				    version = version + 1,
				    updated_at = now()
				WHERE tenant_id = :tenantId AND product_id = :productId
				""")
				.param("afterS", afterS)
				.param("tenantId", cmd.tenantId())
				.param("productId", original.productId())
				.update();

		String reasonText = cmd.reasonDetail() != null ? cmd.reasonDetail() : cmd.reasonCode();
		InsertedTx inserted;
		try {
			inserted = jdbc.sql("""
					INSERT INTO stock_transactions (
					    tenant_id, product_id, movement_type, quantity_delta,
					    on_hand_before, on_hand_after, reserved_before, reserved_after,
					    operation_id, actor_user_id, source_service, reason, occurred_at,
					    is_initial_stock, reason_code, reason_detail, compensated_transaction_id
					)
					VALUES (
					    :tenantId, :productId, :movementType, :delta,
					    :beforeS, :afterS, :beforeR, :afterR,
					    :operationId, :actorUserId, :sourceService, :reason, now(),
					    false, :reasonCode, :reasonDetail, :origTxId
					)
					RETURNING transaction_id, occurred_at
					""")
					.param("tenantId", cmd.tenantId())
					.param("productId", original.productId())
					.param("movementType", compensationMovement)
					.param("delta", delta)
					.param("beforeS", beforeS)
					.param("afterS", afterS)
					.param("beforeR", beforeR)
					.param("afterR", beforeR)
					.param("operationId", claim.operationId())
					.param("actorUserId", cmd.actorUserId())
					.param("sourceService", SOURCE_SERVICE)
					.param("reason", reasonText)
					.param("reasonCode", cmd.reasonCode())
					.param("reasonDetail", cmd.reasonDetail())
					.param("origTxId", cmd.originalTransactionId())
					.query((rs, rowNum) -> new InsertedTx(
							rs.getObject("transaction_id", UUID.class),
							rs.getTimestamp("occurred_at").toInstant()))
					.single();
		} catch (DataIntegrityViolationException ex) {
			throw InventoryException.conflict(
					"TRANSACTION_ALREADY_COMPENSATED",
					"Giao dịch gốc này đã được bù trước đó (ràng buộc duy nhất).");
		}

		outboxStore.enqueue(
				cmd.tenantId(),
				"STOCK_BALANCE_CHANGED",
				1,
				"PRODUCT_BALANCE",
				original.productId(),
				objectMapper.writeValueAsString(Map.of(
						"tenantId", cmd.tenantId(),
						"productId", original.productId(),
						"transactionId", inserted.transactionId(),
						"compensatedTransactionId", cmd.originalTransactionId())));

		CompensateResult result = new CompensateResult(
				inserted.transactionId(), cmd.originalTransactionId(), original.productId(),
				compensationMovement, delta, beforeS, afterS, beforeR, beforeR, afterA,
				original.unitCode(), cmd.reasonCode(), cmd.reasonDetail(), inserted.occurredAt(), false);
		operations.markSucceeded(cmd.tenantId(), claim.operationId(), objectMapper.writeValueAsString(result));
		return result;
	}

	private static void validateCompensableOriginal(OriginalTransactionInfo original, BigDecimal qty) {
		if (original.initialStock()
				|| original.compensatedTransactionId() != null
				|| (!"STOCK_IN".equals(original.movementType()) && !"STOCK_OUT".equals(original.movementType()))) {
			throw InventoryException.badRequest(
					"TRANSACTION_NOT_COMPENSABLE",
					"Chỉ được bù giao dịch nhập hoặc xuất thủ công; không bù tồn ban đầu, xuất bán, nhận trả, kiểm kê hoặc giao dịch bù.");
		}
		BigDecimal maxQty = original.deltaQuantity().abs();
		if (qty.compareTo(maxQty) > 0) {
			throw InventoryException.badRequest(
					"COMPENSATION_EXCEEDS_ORIGINAL",
					"Số lượng bù (" + qty.toPlainString() + ") không được vượt quá số lượng gốc (" + maxQty.toPlainString() + ").",
					Map.of("quantity", "Số lượng bù tối đa là " + maxQty.toPlainString() + "."));
		}
	}

	private Map<UUID, LockedBalance> lockBalancesOrdered(UUID tenantId, List<UUID> sortedIds) {
		List<LockedBalanceWithId> rows = jdbc.sql("""
				SELECT product_id, on_hand_quantity, reserved_quantity, minimum_quantity, version
				FROM inventory_balances
				WHERE tenant_id = :tenantId AND product_id IN (:ids)
				ORDER BY product_id ASC
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("ids", sortedIds)
				.query((rs, rowNum) -> new LockedBalanceWithId(
						rs.getObject("product_id", UUID.class),
						rs.getBigDecimal("on_hand_quantity"),
						rs.getBigDecimal("reserved_quantity"),
						rs.getBigDecimal("minimum_quantity"),
						rs.getLong("version")))
				.list();

		Map<UUID, LockedBalance> map = new LinkedHashMap<>();
		for (LockedBalanceWithId row : rows) {
			map.put(row.productId(), new LockedBalance(row.onHand(), row.reserved(), row.minimum(), row.version()));
		}
		return map;
	}

	private <T> T readStored(String json, Class<T> type) {
		if (json == null || json.isBlank()) {
			throw InventoryException.serviceUnavailable("OPERATION_RESULT_MISSING", "Không đọc được kết quả thao tác đã lưu.");
		}
		return objectMapper.readValue(json, type);
	}

	private static VoucherResult withReplayed(VoucherResult r, boolean replayed) {
		return new VoucherResult(
				r.voucherId(), r.voucherCode(), r.voucherType(), r.reasonCode(), r.reasonDetail(),
				r.sourceName(), r.note(), r.actorUserId(), r.createdAt(), r.alertId(), r.lines(), replayed);
	}

	private record CreatedVoucher(UUID voucherId, String voucherCode, Instant createdAt) {
	}

	private record InsertedTx(UUID transactionId, Instant occurredAt) {
	}

	private record LockedBalance(BigDecimal onHand, BigDecimal reserved, BigDecimal minimum, long version) {
	}

	private record LockedBalanceWithId(UUID productId, BigDecimal onHand, BigDecimal reserved, BigDecimal minimum, long version) {
	}
}
