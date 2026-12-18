package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.OutboxStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Reservation persistence. Balance and ledger writes follow {@link JdbcVoucherStore}: balances locked by product_id
 * ascending FOR UPDATE, version + 1, append-only stock_transactions, outbox in the same transaction.
 * Lock order is always reservation row, then balances.
 */
@Repository
public class JdbcReservationStore implements ReservationStore {

	public static final String OP_RESERVE = "RESERVE_ORDER";
	public static final String OP_GUARANTEE = "GUARANTEE_RESERVATION";
	public static final String OP_COMMIT = "COMMIT_RESERVATION";

	private static final String SELF = "inventory-service";

	private final JdbcClient jdbc;
	private final IdempotencyService idempotency;
	private final ActiveCountLockChecker activeCountLocks;
	private final OutboxStore outboxStore;
	private final ObjectMapper objectMapper;

	public JdbcReservationStore(
			JdbcClient jdbc,
			IdempotencyService idempotency,
			ActiveCountLockChecker activeCountLocks,
			OutboxStore outboxStore,
			ObjectMapper objectMapper) {
		this.jdbc = jdbc;
		this.idempotency = idempotency;
		this.activeCountLocks = activeCountLocks;
		this.outboxStore = outboxStore;
		this.objectMapper = objectMapper;
	}

	// ---------------------------------------------------------------- reserve

	@Override
	@Transactional
	public ReservationView reserve(ReserveCommand cmd) {
		List<ReservationLine> lines = cmd.lines().stream()
				.sorted(Comparator.comparing(ReservationLine::productId))
				.toList();
		ReserveHash hash = new ReserveHash(cmd.orderId(), lines.stream()
				.map(l -> new HashLine(l.orderItemId(), l.productId(), l.quantity().toPlainString()))
				.toList());
		IdempotentRequest request = new IdempotentRequest(cmd.tenantId(), OP_RESERVE, cmd.requestKey(),
				idempotency.hash(null, hash), cmd.actorUserId(), cmd.sourceService());
		ReservationView view = idempotency.execute(request, ReservationView.class,
				operationId -> doReserve(cmd, lines));
		return find(cmd.tenantId(), view.reservationId()).orElse(view);
	}

	private ReservationView doReserve(ReserveCommand cmd, List<ReservationLine> lines) {
		UUID tenantId = cmd.tenantId();
		// Serializes concurrent reserves of one order even when they carry different idempotency keys.
		jdbc.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(CAST(:lockKey AS text), 0))")
				.param("lockKey", "inventory-reservation:" + tenantId + ":" + cmd.orderId())
				.query(Integer.class)
				.single();

		Optional<UUID> active = jdbc.sql("""
				SELECT reservation_id FROM stock_reservations
				WHERE tenant_id = :tenantId AND order_id = :orderId AND status = 'ACTIVE'
				""")
				.param("tenantId", tenantId)
				.param("orderId", cmd.orderId())
				.query(UUID.class)
				.optional();
		if (active.isPresent()) {
			return find(tenantId, active.get()).orElseThrow();
		}
		Boolean committed = jdbc.sql("""
				SELECT EXISTS (
				    SELECT 1 FROM stock_reservations
				    WHERE tenant_id = :tenantId AND order_id = :orderId AND status = 'COMMITTED'
				)
				""")
				.param("tenantId", tenantId)
				.param("orderId", cmd.orderId())
				.query(Boolean.class)
				.single();
		if (Boolean.TRUE.equals(committed)) {
			throw DomainException.conflict("ORDER_ALREADY_COMMITTED", "Đơn hàng đã được trừ kho, không thể giữ hàng lại.");
		}

		List<UUID> productIds = lines.stream().map(ReservationLine::productId).toList();
		Map<UUID, LockedBalance> balances = lockBalancesOrdered(tenantId, productIds);

		Set<UUID> countLocked = activeCountLocks.findActiveCountProductIds(tenantId, productIds);
		if (!countLocked.isEmpty()) {
			Map<String, String> errors = new LinkedHashMap<>();
			for (UUID productId : productIds) {
				if (countLocked.contains(productId)) {
					errors.put(productId.toString(), "Sản phẩm đang trong phiên kiểm kê.");
				}
			}
			throw new DomainException(HttpStatus.CONFLICT, "COUNT_LOCKED",
					"Một hoặc nhiều sản phẩm đang được kiểm kê, chưa thể giữ hàng.", errors);
		}

		Map<String, String> scaleErrors = new LinkedHashMap<>();
		Map<String, String> stockErrors = new LinkedHashMap<>();
		for (ReservationLine line : lines) {
			LockedBalance bal = balances.get(line.productId());
			if (bal == null) {
				stockErrors.put(line.productId().toString(), "Sản phẩm chưa có tồn kho (khả dụng 0).");
				continue;
			}
			if (line.quantity().stripTrailingZeros().scale() > bal.quantityScale()) {
				scaleErrors.put(line.productId().toString(),
						"Số lượng chỉ được có tối đa " + bal.quantityScale() + " chữ số thập phân.");
				continue;
			}
			BigDecimal available = bal.onHand().subtract(bal.reserved());
			if (available.compareTo(line.quantity()) < 0) {
				stockErrors.put(line.productId().toString(), "Khả dụng " + available.toPlainString()
						+ " < yêu cầu " + line.quantity().toPlainString() + ".");
			}
		}
		if (!scaleErrors.isEmpty()) {
			throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng không đúng đơn vị tính của sản phẩm.", scaleErrors);
		}
		if (!stockErrors.isEmpty()) {
			throw new DomainException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
					"Không đủ tồn kho khả dụng để giữ hàng cho đơn.", stockErrors);
		}

		UUID reservationId = jdbc.sql("""
				INSERT INTO stock_reservations (tenant_id, order_id, status, expires_at)
				VALUES (:tenantId, :orderId, 'ACTIVE', now() + (:holdMinutes * interval '1 minute'))
				RETURNING reservation_id
				""")
				.param("tenantId", tenantId)
				.param("orderId", cmd.orderId())
				.param("holdMinutes", cmd.holdMinutes())
				.query(UUID.class)
				.single();

		String source = cmd.sourceService();
		for (ReservationLine line : lines) {
			jdbc.sql("""
					INSERT INTO stock_reservation_items (
					    tenant_id, reservation_id, order_id, order_item_id, product_id, quantity
					)
					VALUES (:tenantId, :reservationId, :orderId, :orderItemId, :productId, :quantity)
					""")
					.param("tenantId", tenantId)
					.param("reservationId", reservationId)
					.param("orderId", cmd.orderId())
					.param("orderItemId", line.orderItemId())
					.param("productId", line.productId())
					.param("quantity", line.quantity())
					.update();
			BigDecimal before = balances.get(line.productId()).reserved();
			moveReserved(tenantId, reservationId, line.productId(), before, line.quantity(),
					"RESERVE", cmd.actorUserId(), source, "Giữ hàng cho đơn " + cmd.orderId());
		}
		return find(tenantId, reservationId).orElseThrow();
	}

	// ---------------------------------------------------------------- read

	@Override
	public Optional<ReservationView> find(UUID tenantId, UUID reservationId) {
		Optional<ReservationView> header = jdbc.sql("""
				SELECT r.reservation_id, r.order_id, r.status, r.expires_at, r.requires_reconciliation,
				       r.created_at, r.committed_at, r.released_at, r.release_reason,
				       EXISTS (
				           SELECT 1 FROM operation_requests o
				           WHERE o.tenant_id = r.tenant_id
				             AND o.operation_type = 'GUARANTEE_RESERVATION'
				             AND o.request_key = r.reservation_id::text
				             AND o.status = 'SUCCEEDED'
				       ) AS guaranteed
				FROM stock_reservations r
				WHERE r.tenant_id = :tenantId AND r.reservation_id = :reservationId
				""")
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.query((rs, rowNum) -> new ReservationView(
						rs.getObject("reservation_id", UUID.class),
						rs.getObject("order_id", UUID.class),
						rs.getString("status"),
						toInstant(rs.getTimestamp("expires_at")),
						rs.getBoolean("guaranteed"),
						rs.getBoolean("requires_reconciliation"),
						toInstant(rs.getTimestamp("created_at")),
						toInstant(rs.getTimestamp("committed_at")),
						toInstant(rs.getTimestamp("released_at")),
						rs.getString("release_reason"),
						List.of()))
				.optional();
		return header.map(h -> new ReservationView(
				h.reservationId(), h.orderId(), h.status(), h.expiresAt(), h.guaranteed(), h.requiresReconciliation(),
				h.createdAt(), h.committedAt(), h.releasedAt(), h.releaseReason(), loadItems(tenantId, reservationId)));
	}

	private List<ReservationLine> loadItems(UUID tenantId, UUID reservationId) {
		return jdbc.sql("""
				SELECT order_item_id, product_id, quantity
				FROM stock_reservation_items
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				ORDER BY product_id ASC
				""")
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.query((rs, rowNum) -> new ReservationLine(
						rs.getObject("order_item_id", UUID.class),
						rs.getObject("product_id", UUID.class),
						rs.getBigDecimal("quantity")))
				.list();
	}

	// ---------------------------------------------------------------- release / expire

	@Override
	@Transactional
	public ReservationView release(UUID tenantId, UUID reservationId, String reason, UUID actorUserId, String sourceService) {
		LockedReservation locked = lockReservation(tenantId, reservationId)
				.orElseThrow(JdbcReservationStore::notFound);
		switch (locked.status()) {
			case STATUS_RELEASED, STATUS_EXPIRED -> {
				return find(tenantId, reservationId).orElseThrow();
			}
			case STATUS_COMMITTED -> throw DomainException.conflict(
					"RESERVATION_COMMITTED", "Phiếu giữ hàng đã được trừ kho, không thể giải phóng.");
			default -> {
				free(tenantId, locked, STATUS_RELEASED, "RELEASE", actorUserId, sourceService,
						reason == null ? "Giải phóng giữ hàng" : reason);
				return find(tenantId, reservationId).orElseThrow();
			}
		}
	}

	@Override
	@Transactional
	public boolean expireIfDue(ExpiryCandidate candidate) {
		UUID tenantId = candidate.tenantId();
		UUID reservationId = candidate.reservationId();
		Optional<LockedReservation> lockedOpt = lockReservation(tenantId, reservationId);
		if (lockedOpt.isEmpty()) {
			return false;
		}
		LockedReservation locked = lockedOpt.get();
		if (!STATUS_ACTIVE.equals(locked.status()) || !locked.due() || locked.requiresReconciliation()
				|| !locked.orderId().equals(candidate.orderId()) || protectedSinceCheck(candidate)) {
			return false;
		}
		free(tenantId, locked, STATUS_EXPIRED, "EXPIRE", null, SELF, "Hết thời gian giữ hàng");
		return true;
	}

	@Override
	public List<ExpiryCandidate> findExpiryCandidates(int limit) {
		return jdbc.sql("""
				SELECT r.tenant_id, r.reservation_id, r.order_id, g.updated_at AS qr_version
				FROM stock_reservations r
				LEFT JOIN operation_requests g ON g.tenant_id = r.tenant_id
				    AND g.operation_type = 'GUARANTEE_RESERVATION'
				    AND g.request_key = r.reservation_id::text AND g.status = 'SUCCEEDED'
				WHERE r.status = 'ACTIVE'
				  AND r.requires_reconciliation = false
				  AND r.expires_at <= now()
				  AND (g.operation_id IS NULL OR g.source_service = 'order-service')
				ORDER BY r.updated_at ASC
				LIMIT :limit
				""")
				.param("limit", limit)
				.query((rs, rowNum) -> new ExpiryCandidate(
						rs.getObject("tenant_id", UUID.class),
						rs.getObject("reservation_id", UUID.class),
						rs.getObject("order_id", UUID.class),
						toInstant(rs.getTimestamp("qr_version"))))
				.list();
	}

	@Override
	@Transactional
	public void markChecked(UUID tenantId, UUID reservationId, boolean requiresReconciliation) {
		jdbc.sql("""
				UPDATE stock_reservations
				SET updated_at = now(),
				    requires_reconciliation = requires_reconciliation OR :flag
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId AND status = 'ACTIVE'
				""")
				.param("flag", requiresReconciliation)
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.update();
	}

	private void free(UUID tenantId, LockedReservation locked, String toStatus, String action,
					  UUID actorUserId, String sourceService, String reason) {
		List<ReservationLine> items = loadItems(tenantId, locked.reservationId());
		Map<UUID, LockedBalance> balances = lockBalancesOrdered(
				tenantId, items.stream().map(ReservationLine::productId).toList());
		for (ReservationLine item : items) {
			BigDecimal before = balances.get(item.productId()).reserved();
			moveReserved(tenantId, locked.reservationId(), item.productId(), before, item.quantity().negate(),
					action, actorUserId, sourceService, reason);
		}
		jdbc.sql("""
				UPDATE stock_reservations
				SET status = :status, released_at = now(), release_reason = :reason, updated_at = now()
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId AND status = 'ACTIVE'
				""")
				.param("status", toStatus)
				.param("reason", reason)
				.param("tenantId", tenantId)
				.param("reservationId", locked.reservationId())
				.update();
	}

	// ---------------------------------------------------------------- guarantee

	@Override
	@Transactional
	public ReservationView guarantee(GuaranteeCommand cmd) {
		LockedReservation locked = lockReservation(cmd.tenantId(), cmd.reservationId()).orElseThrow(JdbcReservationStore::notFound);
		requireSameOrder(locked.orderId(), cmd.orderId());
		if (!STATUS_ACTIVE.equals(locked.status())) {
			throw notActive(locked.status());
		}
		IdempotentRequest request = new IdempotentRequest(cmd.tenantId(), OP_GUARANTEE, cmd.reservationId().toString(),
				idempotency.hash(null, new GuaranteeHash(cmd.reservationId(), cmd.orderId())),
				cmd.actorUserId(), cmd.sourceService());
		idempotency.execute(request, GuaranteeRecord.class, operationId ->
				new GuaranteeRecord(cmd.reservationId(), cmd.orderId(), cmd.operationId(), Instant.now()));
		// Every replay also invalidates a scheduler snapshot. Cash protection may replace QR, never vice versa.
		jdbc.sql("""
				UPDATE operation_requests
				SET updated_at = GREATEST(clock_timestamp(), updated_at + interval '1 microsecond'),
				    source_service = :source
				WHERE tenant_id = :tenant AND operation_type = 'GUARANTEE_RESERVATION'
				  AND request_key = :key AND source_service = 'order-service'
				""").param("source", cmd.sourceService()).param("tenant", cmd.tenantId())
				.param("key", cmd.reservationId().toString()).update();
		return find(cmd.tenantId(), cmd.reservationId()).orElseThrow();
	}

	private boolean protectedSinceCheck(ExpiryCandidate candidate) {
		return Boolean.TRUE.equals(jdbc.sql("""
				SELECT EXISTS (
				    SELECT 1 FROM operation_requests
				    WHERE tenant_id = :tenantId
				      AND operation_type = 'GUARANTEE_RESERVATION'
				      AND request_key = :requestKey
				      AND status = 'SUCCEEDED'
				      AND (source_service IS DISTINCT FROM 'order-service'
				           OR updated_at IS DISTINCT FROM CAST(:version AS timestamptz))
				)
				""")
				.param("tenantId", candidate.tenantId())
				.param("requestKey", candidate.reservationId().toString())
				.param("version", candidate.qrGuaranteeVersion() == null ? null : Timestamp.from(candidate.qrGuaranteeVersion()))
				.query(Boolean.class)
				.single());
	}

	// ---------------------------------------------------------------- commit

	@Override
	@Transactional
	public CommitResult commit(CommitCommand cmd) {
		ReservationView current = find(cmd.tenantId(), cmd.reservationId()).orElseThrow(JdbcReservationStore::notFound);
		requireSameOrder(current.orderId(), cmd.orderId());
		IdempotentRequest request = new IdempotentRequest(cmd.tenantId(), OP_COMMIT, cmd.reservationId().toString(),
				idempotency.hash(null, new CommitHash(cmd.reservationId(), cmd.orderId())),
				cmd.actorUserId(), cmd.sourceService());
		return idempotency.execute(request, CommitResult.class, operationId -> doCommit(cmd, operationId));
	}

	private CommitResult doCommit(CommitCommand cmd, UUID operationId) {
		UUID tenantId = cmd.tenantId();
		LockedReservation locked = lockReservation(tenantId, cmd.reservationId())
				.orElseThrow(JdbcReservationStore::notFound);
		if (!STATUS_ACTIVE.equals(locked.status())) {
			throw notActive(locked.status());
		}
		List<ReservationLine> items = loadItems(tenantId, locked.reservationId());
		Map<UUID, LockedBalance> balances = lockBalancesOrdered(
				tenantId, items.stream().map(ReservationLine::productId).toList());

		List<CommitLine> lines = new ArrayList<>(items.size());
		for (ReservationLine item : items) {
			LockedBalance bal = balances.get(item.productId());
			BigDecimal beforeS = bal.onHand();
			BigDecimal beforeR = bal.reserved();
			BigDecimal afterS = beforeS.subtract(item.quantity());
			BigDecimal afterR = beforeR.subtract(item.quantity());
			if (afterR.signum() < 0 || afterS.compareTo(afterR) < 0) {
				throw new IllegalStateException("Reserved quantity out of sync for product " + item.productId());
			}

			jdbc.sql("""
					UPDATE inventory_balances
					SET on_hand_quantity = :afterS,
					    reserved_quantity = :afterR,
					    version = version + 1,
					    updated_at = now()
					WHERE tenant_id = :tenantId AND product_id = :productId
					""")
					.param("afterS", afterS)
					.param("afterR", afterR)
					.param("tenantId", tenantId)
					.param("productId", item.productId())
					.update();

			UUID txId = jdbc.sql("""
					INSERT INTO stock_transactions (
					    tenant_id, product_id, movement_type, quantity_delta,
					    on_hand_before, on_hand_after, reserved_before, reserved_after,
					    order_id, order_item_id, reservation_id,
					    operation_id, actor_user_id, source_service, reason, occurred_at
					)
					VALUES (
					    :tenantId, :productId, 'SALE_OUT', :delta,
					    :beforeS, :afterS, :beforeR, :afterR,
					    :orderId, :orderItemId, :reservationId,
					    :operationId, :actorUserId, :sourceService, :reason, now()
					)
					RETURNING transaction_id
					""")
					.param("tenantId", tenantId)
					.param("productId", item.productId())
					.param("delta", item.quantity().negate())
					.param("beforeS", beforeS)
					.param("afterS", afterS)
					.param("beforeR", beforeR)
					.param("afterR", afterR)
					.param("orderId", locked.orderId())
					.param("orderItemId", item.orderItemId())
					.param("reservationId", locked.reservationId())
					.param("operationId", operationId)
					.param("actorUserId", cmd.actorUserId())
					.param("sourceService", cmd.sourceService())
					.param("reason", "Xuất bán theo đơn " + locked.orderId())
					.query(UUID.class)
					.single();

			insertHistory(tenantId, locked.reservationId(), item.productId(), item.quantity().negate(), beforeR, afterR,
					"COMMIT", cmd.actorUserId(), cmd.sourceService(), "Trừ kho khi hoàn tất đơn");
			lines.add(new CommitLine(item.orderItemId(), item.productId(), txId));
		}

		jdbc.sql("""
				UPDATE stock_reservations
				SET status = 'COMMITTED', committed_at = now(), updated_at = now()
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId AND status = 'ACTIVE'
				""")
				.param("tenantId", tenantId)
				.param("reservationId", locked.reservationId())
				.update();

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("tenantId", tenantId);
		payload.put("reservationId", locked.reservationId());
		payload.put("orderId", locked.orderId());
		payload.put("movementType", "SALE_OUT");
		payload.put("lineCount", lines.size());
		outboxStore.enqueue(tenantId, "STOCK_BALANCE_CHANGED", 1, "STOCK_RESERVATION", locked.reservationId(),
				objectMapper.writeValueAsString(payload));

		return new CommitResult(locked.reservationId(), locked.orderId(), operationId, lines);
	}

	// ---------------------------------------------------------------- helpers

	private void moveReserved(UUID tenantId, UUID reservationId, UUID productId, BigDecimal before, BigDecimal delta,
							  String action, UUID actorUserId, String sourceService, String reason) {
		BigDecimal after = before.add(delta);
		jdbc.sql("""
				UPDATE inventory_balances
				SET reserved_quantity = :after,
				    version = version + 1,
				    updated_at = now()
				WHERE tenant_id = :tenantId AND product_id = :productId
				""")
				.param("after", after)
				.param("tenantId", tenantId)
				.param("productId", productId)
				.update();
		insertHistory(tenantId, reservationId, productId, delta, before, after, action, actorUserId, sourceService, reason);
	}

	private void insertHistory(UUID tenantId, UUID reservationId, UUID productId, BigDecimal delta,
							   BigDecimal before, BigDecimal after, String action,
							   UUID actorUserId, String sourceService, String reason) {
		jdbc.sql("""
				INSERT INTO reservation_history (
				    tenant_id, reservation_id, product_id, action, quantity_delta,
				    reserved_before, reserved_after, actor_user_id, source_service, reason, occurred_at
				)
				VALUES (
				    :tenantId, :reservationId, :productId, :action, :delta,
				    :before, :after, :actorUserId, :sourceService, :reason, now()
				)
				""")
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.param("productId", productId)
				.param("action", action)
				.param("delta", delta)
				.param("before", before)
				.param("after", after)
				.param("actorUserId", actorUserId)
				.param("sourceService", sourceService)
				.param("reason", reason)
				.update();
	}

	private Optional<LockedReservation> lockReservation(UUID tenantId, UUID reservationId) {
		return jdbc.sql("""
				SELECT reservation_id, order_id, status, requires_reconciliation, expires_at <= now() AS due
				FROM stock_reservations
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.query((rs, rowNum) -> new LockedReservation(
						rs.getObject("reservation_id", UUID.class),
						rs.getObject("order_id", UUID.class),
						rs.getString("status"),
						rs.getBoolean("requires_reconciliation"),
						rs.getBoolean("due")))
				.optional();
	}

	/** Same statement as {@link JdbcVoucherStore}: deterministic product_id ascending row locks. */
	private Map<UUID, LockedBalance> lockBalancesOrdered(UUID tenantId, List<UUID> productIds) {
		Map<UUID, LockedBalance> map = new LinkedHashMap<>();
		if (productIds.isEmpty()) {
			return map;
		}
		jdbc.sql("""
				SELECT product_id, on_hand_quantity, reserved_quantity, quantity_scale
				FROM inventory_balances
				WHERE tenant_id = :tenantId AND product_id IN (:ids)
				ORDER BY product_id ASC
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("ids", productIds.stream().sorted().toList())
				.query((rs, rowNum) -> new LockedBalanceWithId(
						rs.getObject("product_id", UUID.class),
						new LockedBalance(
								rs.getBigDecimal("on_hand_quantity"),
								rs.getBigDecimal("reserved_quantity"),
								rs.getInt("quantity_scale"))))
				.list()
				.forEach(row -> map.put(row.productId(), row.balance()));
		return map;
	}

	private static void requireSameOrder(UUID reservationOrderId, UUID requestedOrderId) {
		if (!reservationOrderId.equals(requestedOrderId)) {
			throw DomainException.conflict("ORDER_MISMATCH", "Phiếu giữ hàng không thuộc đơn hàng này.");
		}
	}

	private static DomainException notFound() {
		return DomainException.notFound("RESERVATION_NOT_FOUND", "Không tìm thấy phiếu giữ hàng.");
	}

	private static DomainException notActive(String status) {
		return DomainException.conflict("RESERVATION_NOT_ACTIVE",
				"Phiếu giữ hàng không còn hiệu lực (trạng thái " + status + ").");
	}

	private static Instant toInstant(Timestamp ts) {
		return ts == null ? null : ts.toInstant();
	}

	private record LockedReservation(UUID reservationId, UUID orderId, String status,
									 boolean requiresReconciliation, boolean due) {
	}

	private record LockedBalance(BigDecimal onHand, BigDecimal reserved, int quantityScale) {
	}

	private record LockedBalanceWithId(UUID productId, LockedBalance balance) {
	}

	record HashLine(UUID orderItemId, UUID productId, String quantity) {
	}

	record ReserveHash(UUID orderId, List<HashLine> lines) {
	}

	record GuaranteeHash(UUID reservationId, UUID orderId) {
	}

	record CommitHash(UUID reservationId, UUID orderId) {
	}

	/** Stored as result_data of the GUARANTEE_RESERVATION operation. */
	public record GuaranteeRecord(UUID reservationId, UUID orderId, UUID paymentOperationId, Instant guaranteedAt) {
	}
}
