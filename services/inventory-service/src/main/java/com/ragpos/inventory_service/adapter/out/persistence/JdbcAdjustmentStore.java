package com.ragpos.inventory_service.adapter.out.persistence;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.inventory_service.application.port.out.AdjustmentStore;
import com.ragpos.inventory_service.application.port.out.OutboxStore;
import com.ragpos.inventory_service.domain.model.AdjustmentStatus;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * PostgreSQL store for stock adjustment approval, rejection, and withdrawal (Plan 04 Task 5).
 * Lock order strictly follows inventory_balances -> stock_adjustment_requests -> stock_counts to prevent deadlocks.
 */
@Repository
public class JdbcAdjustmentStore implements AdjustmentStore {

	private static final String SOURCE_SERVICE = "inventory-service";

	private final JdbcClient jdbc;
	private final OperationRequestSupport operations;
	private final OutboxStore outboxStore;
	private final ObjectMapper objectMapper;
	private final Clock clock;

	@Autowired
	public JdbcAdjustmentStore(
			JdbcClient jdbc,
			OperationRequestSupport operations,
			OutboxStore outboxStore,
			ObjectMapper objectMapper,
			ObjectProvider<Clock> clockProvider) {
		this(jdbc, operations, outboxStore, objectMapper, clockProvider.getIfAvailable(Clock::systemUTC));
	}

	public JdbcAdjustmentStore(
			JdbcClient jdbc,
			OperationRequestSupport operations,
			OutboxStore outboxStore,
			ObjectMapper objectMapper,
			Clock clock) {
		this.jdbc = jdbc;
		this.operations = operations;
		this.outboxStore = outboxStore;
		this.objectMapper = objectMapper;
		this.clock = clock;
	}

	@Override
	@Transactional
	public AdjustmentDecisionResult approve(
			UUID tenantId,
			UUID actorUserId,
			UUID adjustmentId,
			String requestKey,
			String requestHash) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				tenantId, InventoryOperationType.APPROVE_ADJUSTMENT, requestKey, requestHash,
				actorUserId, SOURCE_SERVICE, adjustmentId);
		if (!claim.claimed()) {
			return readStored(claim.existingResultJson());
		}

		AdjustmentMeta meta = findMeta(tenantId, adjustmentId)
				.orElseThrow(() -> InventoryException.notFound(
						"ADJUSTMENT_NOT_FOUND", "Không tìm thấy yêu cầu điều chỉnh."));

		LockedBalance bal = lockBalance(tenantId, meta.productId())
				.orElseThrow(() -> InventoryException.conflict(
						"BALANCE_NOT_FOUND", "Không tìm thấy số dư tồn kho của sản phẩm."));
		LockedAdjustment adj = lockAdjustment(tenantId, adjustmentId)
				.orElseThrow(() -> InventoryException.notFound(
						"ADJUSTMENT_NOT_FOUND", "Không tìm thấy yêu cầu điều chỉnh."));
		BigDecimal delta = lockCountDelta(tenantId, adj.countId())
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_NOT_FOUND", "Không tìm thấy bản ghi kiểm kê gốc."));
		Instant now = clock.instant();

		if (adj.status() != AdjustmentStatus.PENDING) {
			throw InventoryException.conflict(
					"ALREADY_DECIDED", "Yêu cầu điều chỉnh đã được xử lý trước đó (" + adj.status() + ").");
		}
		if (adj.requestedBy().equals(actorUserId)) {
			throw InventoryException.forbidden(
					"SELF_APPROVAL_FORBIDDEN", "Không được phép tự duyệt yêu cầu điều chỉnh do chính mình gửi.");
		}
		if (delta.compareTo(BigDecimal.ZERO) == 0) {
			throw InventoryException.conflict("ZERO_DELTA_ADJUSTMENT", "Chênh lệch bằng 0 không thể duyệt biến động kho.");
		}

		BigDecimal afterOnHand = bal.onHand().add(delta);
		if (afterOnHand.compareTo(bal.reserved()) < 0) {
			throw InventoryException.conflict(
					"ADJUSTMENT_BELOW_RESERVED",
					"Không thể duyệt điều chỉnh vì tồn sau điều chỉnh (" + afterOnHand.toPlainString()
							+ ") nhỏ hơn tồn đang giữ (" + bal.reserved().toPlainString() + ").");
		}
		if (afterOnHand.compareTo(InventoryRules.MAX_NUMERIC_18_3) > 0) {
			throw InventoryException.badRequest("QUANTITY_OUT_OF_RANGE", "Tồn sau điều chỉnh vượt quá giới hạn NUMERIC(18,3).");
		}

		Timestamp nowTs = Timestamp.from(now);
		jdbc.sql("""
				UPDATE inventory_balances
				SET on_hand_quantity = :afterOnHand,
				    version = version + 1,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND product_id = :productId
				""")
				.param("afterOnHand", afterOnHand)
				.param("now", nowTs)
				.param("tenantId", tenantId)
				.param("productId", meta.productId())
				.update();

		jdbc.sql("""
				UPDATE stock_adjustment_requests
				SET status = 'APPROVED',
				    decided_by = :actorId,
				    decided_at = :now
				WHERE tenant_id = :tenantId AND adjustment_id = :adjustmentId AND status = 'PENDING'
				""")
				.param("actorId", actorUserId)
				.param("now", nowTs)
				.param("tenantId", tenantId)
				.param("adjustmentId", adjustmentId)
				.update();

		UUID txId = jdbc.sql("""
				INSERT INTO stock_transactions (
				    tenant_id, product_id, movement_type, quantity_delta,
				    on_hand_before, on_hand_after, reserved_before, reserved_after,
				    adjustment_id, operation_id, actor_user_id, source_service, reason, occurred_at
				)
				VALUES (
				    :tenantId, :productId, 'ADJUSTMENT', :delta,
				    :beforeS, :afterS, :beforeR, :afterR,
				    :adjustmentId, :operationId, :actorUserId, :sourceService, :reason, :now
				)
				RETURNING transaction_id
				""")
				.param("tenantId", tenantId)
				.param("productId", meta.productId())
				.param("delta", delta)
				.param("beforeS", bal.onHand())
				.param("afterS", afterOnHand)
				.param("beforeR", bal.reserved())
				.param("afterR", bal.reserved())
				.param("adjustmentId", adjustmentId)
				.param("operationId", claim.operationId())
				.param("actorUserId", actorUserId)
				.param("sourceService", SOURCE_SERVICE)
				.param("reason", adj.reason())
				.param("now", nowTs)
				.query(UUID.class)
				.single();

		outboxStore.enqueue(
				tenantId,
				"STOCK_ADJUSTMENT_APPROVED",
				1,
				"STOCK_ADJUSTMENT",
				adjustmentId,
				objectMapper.writeValueAsString(Map.of(
						"tenantId", tenantId,
						"adjustmentId", adjustmentId,
						"productId", meta.productId(),
						"transactionId", txId,
						"deltaQuantity", delta)));

		AdjustmentDecisionResult fresh = new AdjustmentDecisionResult(
				adjustmentId,
				adj.countId(),
				meta.productId(),
				AdjustmentStatus.APPROVED.name(),
				delta,
				txId,
				bal.onHand(),
				afterOnHand,
				bal.reserved(),
				null,
				null,
				now,
				null,
				false);
		operations.markSucceeded(tenantId, claim.operationId(), serializeDecision(fresh));
		return fresh;
	}

	@Override
	@Transactional
	public AdjustmentDecisionResult reject(
			UUID tenantId,
			UUID actorUserId,
			UUID adjustmentId,
			String decisionReason,
			String requestKey,
			String requestHash) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				tenantId, InventoryOperationType.REJECT_ADJUSTMENT, requestKey, requestHash,
				actorUserId, SOURCE_SERVICE, adjustmentId);
		if (!claim.claimed()) {
			return readStored(claim.existingResultJson());
		}

		AdjustmentMeta meta = findMeta(tenantId, adjustmentId)
				.orElseThrow(() -> InventoryException.notFound(
						"ADJUSTMENT_NOT_FOUND", "Không tìm thấy yêu cầu điều chỉnh."));
		lockBalance(tenantId, meta.productId());
		LockedAdjustment adj = lockAdjustment(tenantId, adjustmentId)
				.orElseThrow(() -> InventoryException.notFound(
						"ADJUSTMENT_NOT_FOUND", "Không tìm thấy yêu cầu điều chỉnh."));
		BigDecimal delta = lockCountDelta(tenantId, adj.countId())
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_NOT_FOUND", "Không tìm thấy bản ghi kiểm kê gốc."));
		Instant now = clock.instant();

		if (adj.status() != AdjustmentStatus.PENDING) {
			throw InventoryException.conflict(
					"ALREADY_DECIDED", "Yêu cầu điều chỉnh đã được xử lý trước đó (" + adj.status() + ").");
		}
		if (adj.requestedBy().equals(actorUserId)) {
			throw InventoryException.forbidden(
					"SELF_APPROVAL_FORBIDDEN", "Không được phép tự từ chối yêu cầu điều chỉnh do chính mình gửi.");
		}

		Timestamp nowTs = Timestamp.from(now);
		jdbc.sql("""
				UPDATE stock_adjustment_requests
				SET status = 'REJECTED',
				    decided_by = :actorId,
				    decided_at = :now,
				    decision_reason = :reason
				WHERE tenant_id = :tenantId AND adjustment_id = :adjustmentId AND status = 'PENDING'
				""")
				.param("actorId", actorUserId)
				.param("now", nowTs)
				.param("reason", decisionReason)
				.param("tenantId", tenantId)
				.param("adjustmentId", adjustmentId)
				.update();

		AdjustmentDecisionResult fresh = new AdjustmentDecisionResult(
				adjustmentId,
				adj.countId(),
				meta.productId(),
				AdjustmentStatus.REJECTED.name(),
				delta,
				null,
				null,
				null,
				null,
				decisionReason,
				null,
				now,
				null,
				false);
		operations.markSucceeded(tenantId, claim.operationId(), serializeDecision(fresh));
		return fresh;
	}

	@Override
	@Transactional
	public AdjustmentDecisionResult withdraw(
			UUID tenantId,
			UUID actorUserId,
			UUID adjustmentId,
			String withdrawReason,
			String requestKey,
			String requestHash) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				tenantId, InventoryOperationType.WITHDRAW_ADJUSTMENT, requestKey, requestHash,
				actorUserId, SOURCE_SERVICE, adjustmentId);
		if (!claim.claimed()) {
			return readStored(claim.existingResultJson());
		}

		AdjustmentMeta meta = findMeta(tenantId, adjustmentId)
				.orElseThrow(() -> InventoryException.notFound(
						"ADJUSTMENT_NOT_FOUND", "Không tìm thấy yêu cầu điều chỉnh."));
		lockBalance(tenantId, meta.productId());
		LockedAdjustment adj = lockAdjustment(tenantId, adjustmentId)
				.orElseThrow(() -> InventoryException.notFound(
						"ADJUSTMENT_NOT_FOUND", "Không tìm thấy yêu cầu điều chỉnh."));
		BigDecimal delta = lockCountDelta(tenantId, adj.countId())
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_NOT_FOUND", "Không tìm thấy bản ghi kiểm kê gốc."));
		Instant now = clock.instant();

		if (!adj.requestedBy().equals(actorUserId)) {
			throw InventoryException.forbidden(
					"FORBIDDEN", "Chỉ người gửi yêu cầu điều chỉnh mới được rút yêu cầu này.");
		}
		if (adj.status() != AdjustmentStatus.PENDING) {
			throw InventoryException.conflict(
					"ALREADY_DECIDED", "Yêu cầu điều chỉnh đã chuyển sang trạng thái " + adj.status() + ", không thể rút.");
		}

		Timestamp nowTs = Timestamp.from(now);
		jdbc.sql("""
				UPDATE stock_adjustment_requests
				SET status = 'WITHDRAWN',
				    withdrawn_at = :now,
				    withdraw_reason = :reason
				WHERE tenant_id = :tenantId AND adjustment_id = :adjustmentId AND status = 'PENDING'
				""")
				.param("now", nowTs)
				.param("reason", withdrawReason)
				.param("tenantId", tenantId)
				.param("adjustmentId", adjustmentId)
				.update();

		AdjustmentDecisionResult fresh = new AdjustmentDecisionResult(
				adjustmentId,
				adj.countId(),
				meta.productId(),
				AdjustmentStatus.WITHDRAWN.name(),
				delta,
				null,
				null,
				null,
				null,
				null,
				withdrawReason,
				null,
				now,
				false);
		operations.markSucceeded(tenantId, claim.operationId(), serializeDecision(fresh));
		return fresh;
	}

	private Optional<AdjustmentMeta> findMeta(UUID tenantId, UUID adjustmentId) {
		return jdbc.sql("""
				SELECT product_id, count_id
				FROM stock_adjustment_requests
				WHERE tenant_id = :tenantId AND adjustment_id = :adjustmentId
				""")
				.param("tenantId", tenantId)
				.param("adjustmentId", adjustmentId)
				.query((rs, rowNum) -> new AdjustmentMeta(
						rs.getObject("product_id", UUID.class),
						rs.getObject("count_id", UUID.class)))
				.optional();
	}

	private Optional<LockedBalance> lockBalance(UUID tenantId, UUID productId) {
		return jdbc.sql("""
				SELECT on_hand_quantity, reserved_quantity
				FROM inventory_balances
				WHERE tenant_id = :tenantId AND product_id = :productId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query((rs, rowNum) -> new LockedBalance(
						rs.getBigDecimal("on_hand_quantity"),
						rs.getBigDecimal("reserved_quantity")))
				.optional();
	}

	private Optional<LockedAdjustment> lockAdjustment(UUID tenantId, UUID adjustmentId) {
		return jdbc.sql("""
				SELECT count_id, status, reason, requested_by
				FROM stock_adjustment_requests
				WHERE tenant_id = :tenantId AND adjustment_id = :adjustmentId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("adjustmentId", adjustmentId)
				.query((rs, rowNum) -> new LockedAdjustment(
						rs.getObject("count_id", UUID.class),
						AdjustmentStatus.valueOf(rs.getString("status")),
						rs.getString("reason"),
						rs.getObject("requested_by", UUID.class)))
				.optional();
	}

	private Optional<BigDecimal> lockCountDelta(UUID tenantId, UUID countId) {
		return jdbc.sql("""
				SELECT delta_quantity
				FROM stock_counts
				WHERE tenant_id = :tenantId AND count_id = :countId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("countId", countId)
				.query(BigDecimal.class)
				.optional();
	}

	private String serializeDecision(AdjustmentDecisionResult res) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("resourceId", res.adjustmentId());
		map.put("adjustmentId", res.adjustmentId());
		map.put("countId", res.countId());
		map.put("productId", res.productId());
		map.put("status", res.status());
		map.put("deltaQuantity", res.deltaQuantity());
		map.put("transactionId", res.transactionId());
		map.put("onHandBefore", res.onHandBefore());
		map.put("onHandAfter", res.onHandAfter());
		map.put("reservedAfter", res.reservedAfter());
		map.put("decisionReason", res.decisionReason());
		map.put("withdrawReason", res.withdrawReason());
		map.put("decidedAt", res.decidedAt());
		map.put("withdrawnAt", res.withdrawnAt());
		return objectMapper.writeValueAsString(map);
	}

	private AdjustmentDecisionResult readStored(String json) {
		if (json == null || json.isBlank()) {
			throw InventoryException.serviceUnavailable(
					"OPERATION_RESULT_MISSING", "Không đọc được kết quả xử lý yêu cầu điều chỉnh.");
		}
		StoredDecision s = objectMapper.readValue(json, StoredDecision.class);
		return new AdjustmentDecisionResult(
				s.adjustmentId(),
				s.countId(),
				s.productId(),
				s.status(),
				s.deltaQuantity(),
				s.transactionId(),
				s.onHandBefore(),
				s.onHandAfter(),
				s.reservedAfter(),
				s.decisionReason(),
				s.withdrawReason(),
				s.decidedAt(),
				s.withdrawnAt(),
				true);
	}

	private record AdjustmentMeta(UUID productId, UUID countId) {
	}

	private record LockedBalance(BigDecimal onHand, BigDecimal reserved) {
	}

	private record LockedAdjustment(
			UUID countId,
			AdjustmentStatus status,
			String reason,
			UUID requestedBy) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record StoredDecision(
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
			Instant withdrawnAt) {
	}
}
