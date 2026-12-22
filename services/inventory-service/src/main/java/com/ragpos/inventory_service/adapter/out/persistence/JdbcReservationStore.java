package com.ragpos.inventory_service.adapter.out.persistence;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient.VerificationOutcome;
import com.ragpos.inventory_service.application.port.out.OutboxStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryException.LineError;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.model.PriceVerificationStatus;
import com.ragpos.inventory_service.domain.model.RejectionClass;
import com.ragpos.inventory_service.domain.model.ReleaseReasonCode;
import com.ragpos.inventory_service.domain.model.ReservationStatus;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * PostgreSQL store for atomic reservations, P15 post-check persistence, F13 commit-safe mismatch,
 * expiry reconciliation, R15/R17 owner alerts, and reservation history queries.
 */
@Repository
public class JdbcReservationStore implements ReservationStore, ReservationStore.OrderAccess {

	private static final String DEFAULT_SOURCE_SERVICE = "order-service";
	private static final String OWNER_SOURCE_SERVICE = "inventory-service";

	private static final Duration RECHECK_LEASE_DURATION = Duration.ofSeconds(30);

	private final JdbcClient jdbc;
	private final OperationRequestSupport operations;
	private final ActiveCountLockChecker activeCountLocks;
	private final OutboxStore outboxStore;
	private final ObjectMapper objectMapper;
	private final Clock clock;

	public JdbcReservationStore(
			JdbcClient jdbc,
			OperationRequestSupport operations,
			ActiveCountLockChecker activeCountLocks,
			OutboxStore outboxStore,
			ObjectMapper objectMapper) {
		this(jdbc, operations, activeCountLocks, outboxStore, objectMapper, Clock.systemUTC());
	}

	@Autowired
	public JdbcReservationStore(
			JdbcClient jdbc,
			OperationRequestSupport operations,
			ActiveCountLockChecker activeCountLocks,
			OutboxStore outboxStore,
			ObjectMapper objectMapper,
			Clock clock) {
		this.jdbc = jdbc;
		this.operations = operations;
		this.activeCountLocks = activeCountLocks;
		this.outboxStore = outboxStore;
		this.objectMapper = objectMapper;
		this.clock = clock == null ? Clock.systemUTC() : clock;
	}

	@Override
	public ReserveOperationCheck beginOrReplayReserve(
			UUID tenantId,
			UUID orderId,
			UUID operationId,
			String requestHash,
			String callerService) {
		String requestKey = operationId.toString();
		Optional<ExistingOp> opOpt = findOp(tenantId, InventoryOperationType.RESERVE_ORDER, requestKey);
		if (opOpt.isEmpty()) {
			return new ReserveOperationCheck.Fresh();
		}
		ExistingOp op = opOpt.get();
		if (op.actorUserId() != null || !Objects.equals(op.sourceService(), callerService)) {
			throw InventoryException.forbidden(
					"INTERNAL_SERVICE_FORBIDDEN", "Khóa thao tác giữ hàng không thuộc quyền dịch vụ gọi.");
		}
		if (!Objects.equals(op.requestHash(), requestHash)) {
			throw InventoryException.idempotencyConflict(
					"Nội dung giữ hàng không khớp với thao tác gốc của operationId này.");
		}
		if ("SUCCEEDED".equals(op.status())) {
			return new ReserveOperationCheck.AlreadySucceeded(
					objectMapper.readValue(op.resultJson(), ReservationResult.class));
		}
		if ("FAILED".equals(op.status())) {
			throw reconstructReserveFailure(op.resultJson(), op.errorMessage());
		}
		if ("PROCESSING".equals(op.status())) {
			Optional<PendingPostCheckRecord> pending = findPendingByOperationId(tenantId, operationId);
			if (pending.isPresent()) {
				PendingPostCheckRecord p = pending.get();
				return new ReserveOperationCheck.ResumePostCheck(
						p.reservationId(), p.orderId(), p.expiresAt(), p.expectedPrices());
			}
			// Check if already compensated or expired before operation_requests updated
			Optional<ReservationRow> byOp = findReservationByReserveOp(tenantId, operationId);
			if (byOp.isPresent()) {
				ReservationRow r = byOp.get();
				if (r.priceVerificationStatus() == PriceVerificationStatus.PRICE_MISMATCH_RELEASED) {
					throw InventoryException.conflict(
							"PRICE_CHANGED_BEFORE_RESERVE", "Giá sản phẩm vừa thay đổi khi đang giữ hàng.");
				}
				if (r.status() == ReservationStatus.EXPIRED) {
					throw InventoryException.conflict(
							"RESERVATION_EXPIRED_DURING_VERIFICATION", "Giữ chỗ đã hết hạn trong lúc đối chiếu.");
				}
			}
			throw InventoryException.inProgress("Yêu cầu giữ hàng với operationId này đang được xử lý.");
		}
		throw InventoryException.serviceUnavailable("OPERATION_STATE_UNKNOWN", "Trạng thái thao tác giữ hàng không xác định.");
	}

	@Override
	@Transactional
	public PendingPostCheckRecord holdStockPendingPostCheck(ReserveHoldCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayService(
				cmd.tenantId(), InventoryOperationType.RESERVE_ORDER, cmd.operationId().toString(),
				cmd.requestHash(), cmd.callerService(), cmd.orderId());
		if (!claim.claimed()) {
			throw InventoryException.inProgress("Thao tác giữ hàng đang được xử lý đồng thời.");
		}

		jdbc.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(CAST(:key AS text), 0))")
				.param("key", "inventory-reservation:" + cmd.tenantId() + ":" + cmd.orderId())
				.query(Integer.class).single();
		if (jdbc.sql("""
				SELECT EXISTS (SELECT FROM stock_reservations
				  WHERE tenant_id=:tenant AND order_id=:orderId AND status='COMMITTED')
				""").param("tenant", cmd.tenantId()).param("orderId", cmd.orderId()).query(Boolean.class).single()) {
			throw InventoryException.conflict("ORDER_ALREADY_COMMITTED", "Đơn đã xuất kho.");
		}

		// Lock balances in productId ASC order before checking active reservation or locks
		List<UUID> sortedProductIds = cmd.lines().stream()
				.map(ReserveLineInput::productId)
				.distinct()
				.sorted(Comparator.naturalOrder())
				.toList();
		Map<UUID, LockedBal> lockedBalances = lockBalancesOrdered(cmd.tenantId(), sortedProductIds);

		Boolean activeOrderExists = jdbc.sql("""
				SELECT EXISTS (
				    SELECT 1 FROM stock_reservations
				    WHERE tenant_id = :tenantId AND order_id = :orderId AND status = 'ACTIVE'
				)
				""")
				.param("tenantId", cmd.tenantId())
				.param("orderId", cmd.orderId())
				.query(Boolean.class)
				.single();
		if (Boolean.TRUE.equals(activeOrderExists)) {
			throw InventoryException.conflict("ACTIVE_RESERVATION_EXISTS", "Đơn hàng đã có bản ghi giữ chỗ đang hiệu lực.");
		}

		List<LineError> lineErrors = new ArrayList<>();
		for (ReserveLineInput line : cmd.lines()) {
			if (line.preCheckError() != null) {
				lineErrors.add(line.preCheckError());
				continue;
			}
			LockedBal bal = lockedBalances.get(line.productId());
			if (bal == null) {
				lineErrors.add(new LineError(
						line.lineIndex(), line.productId(), "BALANCE_NOT_FOUND",
						"Sản phẩm chưa được khởi tạo tồn kho.",
						BigDecimal.ZERO, line.orderItemId(), line.quantity(), null, null));
				continue;
			}
			if (activeCountLocks.isLockedForCount(cmd.tenantId(), line.productId())) {
				lineErrors.add(new LineError(
						line.lineIndex(), line.productId(), "PRODUCT_COUNT_IN_PROGRESS",
						"Sản phẩm đang trong phiên kiểm kê mù nên tạm khóa bán.",
						bal.available(), line.orderItemId(), line.quantity(), null, null));
				continue;
			}
			if (bal.available().compareTo(line.quantity()) < 0) {
				lineErrors.add(new LineError(
						line.lineIndex(), line.productId(), "INSUFFICIENT_AVAILABLE",
						"Số lượng khả dụng không đủ cho yêu cầu giữ hàng.",
						bal.available(), line.orderItemId(), line.quantity(), null, null));
			}
		}

		if (!lineErrors.isEmpty()) {
			String primaryCode = lineErrors.stream()
					.anyMatch(e -> "PRICE_CHANGED_BEFORE_RESERVE".equals(e.code()))
					? "PRICE_CHANGED_BEFORE_RESERVE"
					: "RESERVATION_REJECTED";
			throw InventoryException.conflictLines(
					primaryCode,
					"Không thể giữ hàng cho đơn hàng do tồn kho khả dụng, kiểm kê hoặc giá sản phẩm thay đổi.",
					lineErrors);
		}

		// D12-05: Compute effective reservation timestamp & 10-minute TTL AFTER acquiring all balance locks.
		Instant lockNow = clock.instant();
		Instant expiresAt = lockNow.plus(Duration.ofMinutes(10));

		List<ExpectedPriceItem> expectedPrices = cmd.lines().stream()
				.map(l -> new ExpectedPriceItem(
						l.lineIndex(), l.orderItemId(), l.productId(),
						l.unitCode(), l.quantityScale(), l.expectedUnitPrice(), l.expectedProductVersion()))
				.toList();
		String snapshotJson = objectMapper.writeValueAsString(expectedPrices);

		UUID reservationId;
		try {
			reservationId = jdbc.sql("""
					INSERT INTO stock_reservations (
					    tenant_id, order_id, status, requires_reconciliation, expires_at,
					    reserve_operation_id, price_verification_status, expected_price_snapshot,
					    created_at, updated_at
					)
					VALUES (
					    :tenantId, :orderId, 'ACTIVE', false, :expiresAt,
					    :reserveOpId, 'PENDING_POST_CHECK', CAST(:snapshot AS JSONB),
					    :now, :now
					)
					RETURNING reservation_id
					""")
					.param("tenantId", cmd.tenantId())
					.param("orderId", cmd.orderId())
					.param("expiresAt", Timestamp.from(expiresAt))
					.param("reserveOpId", cmd.operationId())
					.param("snapshot", snapshotJson)
					.param("now", Timestamp.from(lockNow))
					.query(UUID.class)
					.single();
		} catch (DataIntegrityViolationException ex) {
			throw InventoryException.conflict("ACTIVE_RESERVATION_EXISTS", "Đơn hàng đã có giữ chỗ ACTIVE đồng thời.");
		}

		for (ReserveLineInput line : cmd.lines()) {
			jdbc.sql("""
					INSERT INTO stock_reservation_items (
					    tenant_id, reservation_id, order_id, order_item_id, product_id, quantity, created_at
					)
					VALUES (
					    :tenantId, :reservationId, :orderId, :orderItemId, :productId, :quantity, :now
					)
					""")
					.param("tenantId", cmd.tenantId())
					.param("reservationId", reservationId)
					.param("orderId", cmd.orderId())
					.param("orderItemId", line.orderItemId())
					.param("productId", line.productId())
					.param("quantity", line.quantity())
					.param("now", Timestamp.from(lockNow))
					.update();

			LockedBal bal = lockedBalances.get(line.productId());
			BigDecimal rBefore = bal.reserved();
			BigDecimal rAfter = rBefore.add(line.quantity());

			jdbc.sql("""
					UPDATE inventory_balances
					SET reserved_quantity = :rAfter, version = version + 1, updated_at = :now
					WHERE tenant_id = :tenantId AND product_id = :productId
					""")
					.param("rAfter", rAfter)
					.param("now", Timestamp.from(lockNow))
					.param("tenantId", cmd.tenantId())
					.param("productId", line.productId())
					.update();
			lockedBalances.put(line.productId(), bal.withReserved(rAfter));

			insertReservationHistory(
					cmd.tenantId(), reservationId, line.productId(), "RESERVE",
					line.quantity(), rBefore, rAfter, null, cmd.callerService(),
					"Giữ hàng đơn " + cmd.orderId(), lockNow);
		}

		// Store reservationId into PROCESSING operation_requests row for lookup visibility
		jdbc.sql("""
				UPDATE operation_requests
				SET result_data = CAST(:resultJson AS JSONB), updated_at = :now
				WHERE tenant_id = :tenantId AND operation_id = :opId AND status = 'PROCESSING'
				""")
				.param("resultJson", objectMapper.writeValueAsString(Map.of(
						"resourceId", reservationId,
						"reservationId", reservationId,
						"orderId", cmd.orderId())))
				.param("now", Timestamp.from(lockNow))
				.param("tenantId", cmd.tenantId())
				.param("opId", claim.operationId())
				.update();

		return new PendingPostCheckRecord(
				cmd.tenantId(), reservationId, cmd.orderId(), cmd.operationId(),
				expiresAt, lockNow, expectedPrices);
	}

	@Override
	@Transactional
	public FinalizeVerifyOutcome finalizeVerified(
			UUID tenantId,
			UUID reservationId,
			UUID operationId,
			Instant now) {
		ReservationRow row = lockReservation(tenantId, reservationId)
				.orElseThrow(() -> InventoryException.notFound("RESERVATION_NOT_FOUND", "Không tìm thấy giữ chỗ."));
		// D12-05: Evaluate clock AFTER acquiring row lock so blocked transactions cannot miss deadline.
		Instant lockNow = clock.instant();
		if (row.status() == ReservationStatus.ACTIVE && row.priceVerificationStatus() == PriceVerificationStatus.VERIFIED) {
			List<ReservationItemView> items = loadItemsOrdered(tenantId, reservationId);
			return new FinalizeVerifyOutcome.Verified(
					new ReservationResult(row.reservationId(), row.orderId(), row.status(), row.priceVerificationStatus(), row.expiresAt(), items));
		}
		if (row.status() != ReservationStatus.ACTIVE || row.priceVerificationStatus() != PriceVerificationStatus.PENDING_POST_CHECK) {
			throw InventoryException.conflict(
					"RESERVATION_POST_CHECK_ALREADY_RESOLVED",
					"Giữ chỗ đã được xử lý trạng thái (" + row.status() + " / " + row.priceVerificationStatus() + ").");
		}
		if (!lockNow.isBefore(row.expiresAt())) {
			expirePendingLocked(tenantId, row, operationId, lockNow);
			return new FinalizeVerifyOutcome.ExpiredDuringVerification(reservationId, row.expiresAt());
		}

		jdbc.sql("""
				UPDATE stock_reservations
				SET price_verification_status = 'VERIFIED', updated_at = :now
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				""")
				.param("now", Timestamp.from(lockNow))
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.update();

		List<ReservationItemView> items = loadItemsOrdered(tenantId, reservationId);
		ReservationResult result = new ReservationResult(
				row.reservationId(), row.orderId(), ReservationStatus.ACTIVE,
				PriceVerificationStatus.VERIFIED, row.expiresAt(), items);

		markReserveOperationStatus(tenantId, operationId, "SUCCEEDED",
				objectMapper.writeValueAsString(result), null, lockNow);
		return new FinalizeVerifyOutcome.Verified(result);
	}

	@Override
	@Transactional
	public void compensatePriceMismatch(
			UUID tenantId,
			UUID reservationId,
			UUID operationId,
			String errorCode,
			String errorMessage,
			Instant now,
			List<LineError> lineErrors) {
		ReservationRow row = lockReservation(tenantId, reservationId).orElse(null);
		if (row == null || row.status() != ReservationStatus.ACTIVE
				|| row.priceVerificationStatus() != PriceVerificationStatus.PENDING_POST_CHECK) {
			return;
		}
		decrementReservedAndLogHistory(
				tenantId, reservationId, "RELEASE", null, OWNER_SOURCE_SERVICE,
				"Tự động giải phóng giữ hàng do giá/trạng thái sản phẩm thay đổi trước khi chốt.", now);

		jdbc.sql("""
				UPDATE stock_reservations
				SET status = 'RELEASED',
				    price_verification_status = 'PRICE_MISMATCH_RELEASED',
				    released_at = :now,
				    release_reason_code = 'PRICE_CHANGED_CONCURRENTLY',
				    release_reason = :reason,
				    requires_reconciliation = false,
				    next_reconciliation_at = NULL,
				    reconciliation_lock_token = NULL,
				    reconciliation_lock_owner = NULL,
				    reconciliation_lock_expires_at = NULL,
				    reconciliation_fence_version = reconciliation_fence_version + 1,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				""")
				.param("now", Timestamp.from(now))
				.param("reason", errorMessage)
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.update();

		Map<String, Object> failJson = new LinkedHashMap<>();
		failJson.put("resourceId", reservationId);
		failJson.put("reservationId", reservationId);
		failJson.put("orderId", row.orderId());
		failJson.put("errorCode", errorCode);
		failJson.put("rejectionClass", RejectionClass.DEFINITIVE_BUSINESS_REJECTION.name());
		failJson.put("lineErrors", lineErrors == null ? List.of() : lineErrors);
		markReserveOperationStatus(tenantId, operationId, "FAILED",
				objectMapper.writeValueAsString(failJson), errorMessage, now);
	}

	@Override
	@Transactional
	public void expireDuringPostCheck(UUID tenantId, UUID reservationId, UUID operationId, Instant now) {
		ReservationRow row = lockReservation(tenantId, reservationId).orElse(null);
		if (row == null || row.status() != ReservationStatus.ACTIVE
				|| row.priceVerificationStatus() != PriceVerificationStatus.PENDING_POST_CHECK) {
			return;
		}
		expirePendingLocked(tenantId, row, operationId, now);
	}

	@Override
	@Transactional
	public void releaseStalePendingPostCheck(
			UUID tenantId, UUID reservationId, UUID operationId, Instant now, String detail) {
		ReservationRow row = lockReservation(tenantId, reservationId).orElse(null);
		if (row == null || row.status() != ReservationStatus.ACTIVE
				|| row.priceVerificationStatus() != PriceVerificationStatus.PENDING_POST_CHECK) {
			return;
		}
		decrementReservedAndLogHistory(
				tenantId, reservationId, "RELEASE", null, OWNER_SOURCE_SERVICE, detail, now);
		jdbc.sql("""
				UPDATE stock_reservations
				SET status = 'RELEASED',
				    released_at = :now,
				    release_reason_code = 'SYSTEM_ERROR',
				    release_reason = :reason,
				    requires_reconciliation = false,
				    next_reconciliation_at = NULL,
				    reconciliation_lock_token = NULL,
				    reconciliation_lock_owner = NULL,
				    reconciliation_lock_expires_at = NULL,
				    reconciliation_fence_version = reconciliation_fence_version + 1,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				""")
				.param("now", Timestamp.from(now))
				.param("reason", detail)
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.update();
		Map<String, Object> failJson = new LinkedHashMap<>();
		failJson.put("resourceId", reservationId);
		failJson.put("reservationId", reservationId);
		failJson.put("orderId", row.orderId());
		failJson.put("errorCode", "PRODUCT_POST_CHECK_TIMEOUT");
		failJson.put("rejectionClass", RejectionClass.TRANSIENT_OR_UNCERTAIN.name());
		markReserveOperationStatus(tenantId, operationId, "FAILED",
				objectMapper.writeValueAsString(failJson), detail, now);
	}

	@Override
	public List<PendingPostCheckRecord> findStalePendingPostChecks(Instant createdBefore, int limit) {
		int safeLimit = Math.max(1, Math.min(limit, 200));
		return jdbc.sql("""
				SELECT tenant_id, reservation_id, order_id, reserve_operation_id,
				       expires_at, created_at, expected_price_snapshot::text AS snapshot_json
				FROM stock_reservations
				WHERE status = 'ACTIVE'
				  AND price_verification_status = 'PENDING_POST_CHECK'
				  AND (created_at <= :createdBefore OR expires_at <= :nowCheck)
				ORDER BY created_at ASC
				LIMIT :limit
				""")
				.param("createdBefore", Timestamp.from(createdBefore))
				.param("nowCheck", Timestamp.from(createdBefore.plusSeconds(15)))
				.param("limit", safeLimit)
				.query((rs, rowNum) -> {
					String rawSnap = rs.getString("snapshot_json");
					List<ExpectedPriceItem> items = rawSnap == null || rawSnap.isBlank()
							? List.of()
							: objectMapper.readValue(rawSnap, new TypeReference<>() {});
					return new PendingPostCheckRecord(
							rs.getObject("tenant_id", UUID.class),
							rs.getObject("reservation_id", UUID.class),
							rs.getObject("order_id", UUID.class),
							rs.getObject("reserve_operation_id", UUID.class),
							rs.getTimestamp("expires_at").toInstant(),
							rs.getTimestamp("created_at").toInstant(),
							items);
				})
				.list();
	}

	@Override
	@Transactional
	public ReleaseResult release(ReleaseCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayService(
				cmd.tenantId(), InventoryOperationType.RELEASE_RESERVATION, cmd.requestKey(),
				cmd.requestHash(), cmd.callerService(), cmd.reservationId());
		if (!claim.claimed()) {
			return objectMapper.readValue(claim.existingResultJson(), ReleaseResult.class);
		}

		ReservationRow row = lockReservation(cmd.tenantId(), cmd.reservationId())
				.filter(r -> cmd.orderId().equals(r.orderId()))
				.orElseThrow(() -> InventoryException.notFound(
						"RESERVATION_NOT_FOUND", "Không tìm thấy bản ghi giữ chỗ khớp đơn hàng."));

		if (row.status() == ReservationStatus.COMMITTED) {
			throw InventoryException.conflict(
					"RESERVATION_ALREADY_COMMITTED",
					"Giữ chỗ đã xuất bán (COMMITTED), không thể giải phóng bằng release.");
		}

		if (row.status() == ReservationStatus.ACTIVE) {
			if ("PAID_CONFIRMED".equals(row.lastReconciliationOutcome())) {
				throw InventoryException.conflict("RESERVATION_PAID", "Đã nhận thanh toán, cần hoàn tất xuất kho.");
			}
			// Only the verified Order closure can end a QR guarantee. Cash claims remain protected.
			boolean protectedPayment = jdbc.sql("""
					SELECT EXISTS (SELECT 1 FROM operation_requests
						WHERE tenant_id = :tenant AND operation_type = 'GUARANTEE_RESERVATION'
						  AND request_key = :key AND status = 'SUCCEEDED'
						  AND (source_service IS DISTINCT FROM 'order-service' OR NOT :closed))
					""").param("tenant", cmd.tenantId()).param("key", cmd.reservationId().toString())
					.param("closed", cmd.paymentClosedVerified() && "order-service".equals(cmd.callerService()))
					.query(Boolean.class).single();
			if (row.reconciliationLockToken() != null || "UNKNOWN".equals(row.lastReconciliationOutcome())
					|| protectedPayment) {
				throw InventoryException.conflict("PAYMENT_UNRESOLVED", "Đang đối soát thanh toán, chưa thể giải phóng.");
			}
		}
		Instant releasedAt = row.releasedAt() != null ? row.releasedAt() : cmd.now();
		ReservationStatus targetStatus = row.status();
		if (row.status() == ReservationStatus.ACTIVE) {
			String reasonText = cmd.reasonCode().name() + ": " + cmd.reasonDetail();
			decrementReservedAndLogHistory(
					cmd.tenantId(), cmd.reservationId(), "RELEASE",
					cmd.actorUserId(), cmd.callerService(), reasonText, cmd.now());

			jdbc.sql("""
					UPDATE stock_reservations
					SET status = 'RELEASED',
					    released_at = :now,
					    release_reason_code = :reasonCode,
					    release_reason = :reasonDetail,
					    requires_reconciliation = false,
					    next_reconciliation_at = NULL,
					    reconciliation_lock_token = NULL,
					    reconciliation_lock_owner = NULL,
					    reconciliation_lock_expires_at = NULL,
					    reconciliation_fence_version = reconciliation_fence_version + 1,
					    updated_at = :now
					WHERE tenant_id = :tenantId AND reservation_id = :reservationId
					""")
					.param("now", Timestamp.from(cmd.now()))
					.param("reasonCode", cmd.reasonCode().name())
					.param("reasonDetail", cmd.reasonDetail())
					.param("tenantId", cmd.tenantId())
					.param("reservationId", cmd.reservationId())
					.update();
			if (row.reserveOperationId() != null) {
				String pendingReleaseFailJson = objectMapper.writeValueAsString(Map.of(
						"resourceId", row.reservationId(),
						"reservationId", row.reservationId(),
						"orderId", row.orderId(),
						"errorCode", "RESERVATION_RELEASED_BEFORE_VERIFICATION",
						"rejectionClass", RejectionClass.DEFINITIVE_BUSINESS_REJECTION.name()));
				markReserveOperationStatus(cmd.tenantId(), row.reserveOperationId(), "FAILED",
						pendingReleaseFailJson, cmd.reasonDetail(), cmd.now());
			}
			targetStatus = ReservationStatus.RELEASED;
			releasedAt = cmd.now();
		}

		ReleaseResult result = new ReleaseResult(row.reservationId(), targetStatus, releasedAt);
		Map<String, Object> stored = new LinkedHashMap<>();
		stored.put("resourceId", row.reservationId());
		stored.put("reservationId", row.reservationId());
		stored.put("orderId", row.orderId());
		stored.put("status", targetStatus.name());
		stored.put("releasedAt", releasedAt.toString());
		operations.markSucceeded(cmd.tenantId(), claim.operationId(), objectMapper.writeValueAsString(stored));
		return result;
	}

	@Override
	@Transactional
	public IssueOutcome issue(IssueCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayService(
				cmd.tenantId(), InventoryOperationType.ISSUE_ORDER, cmd.operationId().toString(),
				cmd.requestHash(), cmd.callerService(), cmd.reservationId());
		if (!claim.claimed()) {
			return new IssueOutcome.Committed(objectMapper.readValue(claim.existingResultJson(), IssueResult.class));
		}

		ReservationRow row = lockReservation(cmd.tenantId(), cmd.reservationId())
				.filter(r -> cmd.orderId().equals(r.orderId()))
				.orElseThrow(() -> InventoryException.notFound(
						"RESERVATION_NOT_FOUND", "Không tìm thấy bản ghi giữ chỗ khớp đơn hàng."));

		if (row.priceVerificationStatus() != PriceVerificationStatus.VERIFIED) {
			throw InventoryException.conflict(
					"RESERVATION_NOT_VERIFIED",
					"Giữ chỗ chưa hoàn tất đối chiếu giá sản phẩm nên chưa thể xuất bán.");
		}
		if (row.status() == ReservationStatus.COMMITTED) {
			throw InventoryException.conflict(
					"RESERVATION_ALREADY_COMMITTED", "Giữ chỗ này đã được xuất bán trước đó bởi thao tác khác.");
		}
		if (row.status() != ReservationStatus.ACTIVE) {
			throw InventoryException.conflict(
					"RESERVATION_NOT_ACTIVE", "Giữ chỗ không còn trạng thái ACTIVE (" + row.status() + ").");
		}

		List<ReservationItemView> heldItems = loadItemsOrdered(cmd.tenantId(), cmd.reservationId());
		String mismatchReason = detectMismatch(heldItems, cmd.items());
		if (mismatchReason != null) {
			// F13: Record requires_reconciliation=true + ISSUE_MISMATCH + RECONCILE history and COMMIT before throwing!
			jdbc.sql("""
					UPDATE stock_reservations
					SET requires_reconciliation = true, last_reconciliation_outcome = 'PAID_CONFIRMED', updated_at = :now
					WHERE tenant_id = :tenantId AND reservation_id = :reservationId
					""")
					.param("now", Timestamp.from(cmd.now()))
					.param("tenantId", cmd.tenantId())
					.param("reservationId", cmd.reservationId())
					.update();

			UUID reconciliationId = jdbc.sql("""
					INSERT INTO reservation_reconciliations (
					    tenant_id, reservation_id, order_id, trigger_type, outcome, detail, occurred_at
					)
					VALUES (
					    :tenantId, :reservationId, :orderId, 'ISSUE_MISMATCH', 'MISMATCH', :detail, :now
					)
					RETURNING reconciliation_id
					""")
					.param("tenantId", cmd.tenantId())
					.param("reservationId", cmd.reservationId())
					.param("orderId", cmd.orderId())
					.param("detail", mismatchReason)
					.param("now", Timestamp.from(cmd.now()))
					.query(UUID.class)
					.single();

			List<UUID> heldPids = heldItems.stream().map(ReservationItemView::productId).distinct().sorted().toList();
			Map<UUID, LockedBal> balMap = lockBalancesOrdered(cmd.tenantId(), heldPids);
			if (!heldItems.isEmpty()) {
				ReservationItemView firstItem = heldItems.getFirst();
				LockedBal bal = balMap.get(firstItem.productId());
				insertReservationHistory(
						cmd.tenantId(), cmd.reservationId(), firstItem.productId(), "RECONCILE",
						BigDecimal.ZERO, bal.reserved(), bal.reserved(), null, cmd.callerService(),
						mismatchReason, cmd.now());
			}

			String failJson = objectMapper.writeValueAsString(Map.of(
					"resourceId", cmd.reservationId(),
					"reservationId", cmd.reservationId(),
					"orderId", cmd.orderId(),
					"reconciliationId", reconciliationId,
					"errorCode", "RESERVATION_LINE_MISMATCH",
					"rejectionClass", RejectionClass.DEFINITIVE_BUSINESS_REJECTION.name()));
			operations.markFailedWithResult(cmd.tenantId(), claim.operationId(), failJson, mismatchReason);
			return new IssueOutcome.MismatchRecorded(reconciliationId, cmd.reservationId(), mismatchReason);
		}

		// Commit SALE_OUT across all held lines ordered by productId ASC (R06, R10, R12)
		List<UUID> sortedPids = heldItems.stream().map(ReservationItemView::productId).distinct().sorted().toList();
		Map<UUID, LockedBal> balMap = lockBalancesOrdered(cmd.tenantId(), sortedPids);
		Map<UUID, UUID> orderItemToSaleTxId = new LinkedHashMap<>();

		for (ReservationItemView item : heldItems) {
			LockedBal bal = balMap.get(item.productId());
			if (bal == null || bal.onHand().compareTo(item.quantity()) < 0 || bal.reserved().compareTo(item.quantity()) < 0) {
				throw InventoryException.conflict("INSUFFICIENT_BALANCE_FOR_ISSUE", "Số dư kho không khớp để hoàn tất xuất bán.");
			}
			BigDecimal sBefore = bal.onHand();
			BigDecimal sAfter = sBefore.subtract(item.quantity());
			BigDecimal rBefore = bal.reserved();
			BigDecimal rAfter = rBefore.subtract(item.quantity());

			jdbc.sql("""
					UPDATE inventory_balances
					SET on_hand_quantity = :sAfter, reserved_quantity = :rAfter, version = version + 1, updated_at = :now
					WHERE tenant_id = :tenantId AND product_id = :productId
					""")
					.param("sAfter", sAfter)
					.param("rAfter", rAfter)
					.param("now", Timestamp.from(cmd.now()))
					.param("tenantId", cmd.tenantId())
					.param("productId", item.productId())
					.update();
			balMap.put(item.productId(), new LockedBal(item.productId(), sAfter, rAfter, sAfter.subtract(rAfter)));

			String reasonText = "Xuất bán đơn hàng " + cmd.orderId();
			insertReservationHistory(
					cmd.tenantId(), cmd.reservationId(), item.productId(), "COMMIT",
					item.quantity().negate(), rBefore, rAfter, cmd.actorUserId(), cmd.callerService(), reasonText, cmd.now());

			UUID txId = jdbc.sql("""
					INSERT INTO stock_transactions (
					    tenant_id, product_id, movement_type, quantity_delta,
					    on_hand_before, on_hand_after, reserved_before, reserved_after,
					    order_id, order_item_id, reservation_id, operation_id,
					    actor_user_id, source_service, reason, occurred_at
					)
					VALUES (
					    :tenantId, :productId, 'SALE_OUT', :delta,
					    :sBefore, :sAfter, :rBefore, :rAfter,
					    :orderId, :orderItemId, :reservationId, :operationId,
					    :actor, :sourceService, :reason, :now
					)
					RETURNING transaction_id
					""")
					.param("tenantId", cmd.tenantId())
					.param("productId", item.productId())
					.param("delta", item.quantity().negate())
					.param("sBefore", sBefore)
					.param("sAfter", sAfter)
					.param("rBefore", rBefore)
					.param("rAfter", rAfter)
					.param("orderId", cmd.orderId())
					.param("orderItemId", item.orderItemId())
					.param("reservationId", cmd.reservationId())
					.param("operationId", claim.operationId())
					.param("actor", cmd.actorUserId())
					.param("sourceService", cmd.callerService())
					.param("reason", reasonText)
					.param("now", Timestamp.from(cmd.now()))
					.query(UUID.class)
					.single();
			orderItemToSaleTxId.put(item.orderItemId(), txId);
		}

		jdbc.sql("""
				UPDATE stock_reservations
				SET status = 'COMMITTED',
				    committed_at = :now,
				    issue_operation_id = :issueOpId,
				    payment_id = :paymentId,
				    requires_reconciliation = false,
				    next_reconciliation_at = NULL,
				    reconciliation_lock_token = NULL,
				    reconciliation_lock_owner = NULL,
				    reconciliation_lock_expires_at = NULL,
				    reconciliation_fence_version = reconciliation_fence_version + 1,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				""")
				.param("now", Timestamp.from(cmd.now()))
				.param("issueOpId", cmd.operationId())
				.param("paymentId", cmd.paymentId())
				.param("tenantId", cmd.tenantId())
				.param("reservationId", cmd.reservationId())
				.update();

		IssueResult result = new IssueResult(claim.operationId(), cmd.reservationId(), cmd.now(), orderItemToSaleTxId);
		Map<String, Object> stored = new LinkedHashMap<>();
		stored.put("resourceId", claim.operationId());
		stored.put("stockOperationId", claim.operationId());
		stored.put("reservationId", cmd.reservationId());
		stored.put("orderId", cmd.orderId());
		stored.put("committedAt", cmd.now().toString());
		stored.put("orderItemToSaleTxId", orderItemToSaleTxId);
		operations.markSucceeded(cmd.tenantId(), claim.operationId(), objectMapper.writeValueAsString(stored));
		return new IssueOutcome.Committed(result);
	}

	@Override
	public List<DueReservationRecord> findDueForReconciliation(Instant now, int limit) {
		int safeLimit = Math.max(1, Math.min(limit, 200));
		return jdbc.sql("""
				SELECT tenant_id, reservation_id, order_id, expires_at,
				       last_reconciliation_at, next_reconciliation_at,
				       reconciliation_attempts, reconciliation_alerted_at, created_at,
				       reconciliation_lock_token, reconciliation_fence_version, last_reconciliation_outcome
				FROM stock_reservations
				WHERE status = 'ACTIVE'
				  AND price_verification_status = 'VERIFIED'
				  AND expires_at <= :now
				  AND (next_reconciliation_at IS NULL OR next_reconciliation_at <= :now)
				  AND (reconciliation_lock_expires_at IS NULL OR reconciliation_lock_expires_at <= :now)
				ORDER BY expires_at ASC, reservation_id ASC
				LIMIT :limit
				""")
				.param("now", Timestamp.from(now))
				.param("limit", safeLimit)
				.query(JdbcReservationStore::mapDueReservationRecord)
				.list();
	}

	@Override
	@Transactional
	public List<DueReservationRecord> claimDueForReconciliation(
			Instant now,
			String ownerId,
			Duration leaseDuration,
			int limit) {
		int safeLimit = Math.max(1, Math.min(limit, 200));
		Instant effectiveNow = now == null ? clock.instant() : now;
		Duration safeLease = (leaseDuration == null || leaseDuration.isNegative() || leaseDuration.isZero())
				? RECHECK_LEASE_DURATION
				: leaseDuration;
		String safeOwner = (ownerId == null || ownerId.isBlank()) ? OWNER_SOURCE_SERVICE : ownerId.trim();
		Instant leaseExpiresAt = effectiveNow.plus(safeLease);
		return jdbc.sql("""
				WITH due AS (
				    SELECT tenant_id, reservation_id
				    FROM stock_reservations
				    WHERE status = 'ACTIVE'
				      AND price_verification_status = 'VERIFIED'
				      AND last_reconciliation_outcome IS DISTINCT FROM 'PAID_CONFIRMED'
				      AND expires_at <= :now
				      AND (next_reconciliation_at IS NULL OR next_reconciliation_at <= :now)
				      AND (reconciliation_lock_expires_at IS NULL OR reconciliation_lock_expires_at <= :now)
				    ORDER BY expires_at ASC, reservation_id ASC
				    LIMIT :limit
				    FOR UPDATE SKIP LOCKED
				)
				UPDATE stock_reservations r
				SET reconciliation_lock_token = gen_random_uuid(),
				    reconciliation_lock_owner = :ownerId,
				    reconciliation_lock_expires_at = :leaseExpiresAt,
				    reconciliation_fence_version = r.reconciliation_fence_version + 1,
				    updated_at = :now
				FROM due
				WHERE r.tenant_id = due.tenant_id
				  AND r.reservation_id = due.reservation_id
				RETURNING r.tenant_id, r.reservation_id, r.order_id, r.expires_at,
				          r.last_reconciliation_at, r.next_reconciliation_at,
				          r.reconciliation_attempts, r.reconciliation_alerted_at, r.created_at,
				          r.reconciliation_lock_token, r.reconciliation_fence_version, r.last_reconciliation_outcome
				""")
				.param("now", Timestamp.from(effectiveNow))
				.param("ownerId", safeOwner)
				.param("leaseExpiresAt", Timestamp.from(leaseExpiresAt))
				.param("limit", safeLimit)
				.query(JdbcReservationStore::mapDueReservationRecord)
				.list();
	}

	@Override
	@Transactional
	public void expireFromReconciliation(
			UUID tenantId,
			UUID reservationId,
			Instant now,
			String triggerType,
			UUID requestedBy,
			String detail) {
		expireFromReconciliation(tenantId, reservationId, null, 0L, now, triggerType, requestedBy, detail);
	}

	@Override
	@Transactional
	public boolean expireFromReconciliation(
			UUID tenantId,
			UUID reservationId,
			UUID lockToken,
			long expectedFenceVersion,
			Instant now,
			String triggerType,
			UUID requestedBy,
			String detail) {
		ReservationRow row = lockReservation(tenantId, reservationId).orElse(null);
		if (row == null || row.status() != ReservationStatus.ACTIVE) {
			return false;
		}
		if (!matchesReconciliationFence(row, lockToken, expectedFenceVersion)) {
			return false;
		}
		if ("PAID_CONFIRMED".equals(row.lastReconciliationOutcome())) {
			releaseReconciliationLeaseLocked(tenantId, reservationId, now);
			return false;
		}
		expireActiveAndEnqueueOutbox(tenantId, row, now, triggerType, requestedBy, detail);
		return true;
	}

	@Override
	@Transactional
	public void recordReconciliationUnknown(
			UUID tenantId,
			UUID reservationId,
			String triggerType,
			UUID requestedBy,
			Instant now,
			Instant nextAttemptAt,
			String detail,
			boolean createOverdueAlert) {
		recordReconciliationUnknown(
				tenantId, reservationId, null, 0L, triggerType, requestedBy, now, nextAttemptAt, detail, createOverdueAlert, true);
	}

	@Override
	@Transactional
	public boolean recordReconciliationUnknown(
			UUID tenantId,
			UUID reservationId,
			UUID lockToken,
			long expectedFenceVersion,
			String triggerType,
			UUID requestedBy,
			Instant now,
			Instant nextAttemptAt,
			String detail,
			boolean createOverdueAlert, boolean completedAttempt) {
		ReservationRow row = lockReservation(tenantId, reservationId).orElse(null);
		if (row == null || row.status() != ReservationStatus.ACTIVE) {
			return false;
		}
		if (!matchesReconciliationFence(row, lockToken, expectedFenceVersion)) {
			return false;
		}
		if ("PAID_CONFIRMED".equals(row.lastReconciliationOutcome())) {
			releaseReconciliationLeaseLocked(tenantId, reservationId, now);
			return false;
		}
		recordUnknownLocked(tenantId, row, triggerType, requestedBy, now, nextAttemptAt, detail, createOverdueAlert, completedAttempt);
		return true;
	}

	@Override
	@Transactional
	public void recordReconciliationPaidConfirmed(
			UUID tenantId,
			UUID reservationId,
			String triggerType,
			UUID requestedBy,
			Instant now,
			String detail) {
		recordReconciliationPaidConfirmed(tenantId, reservationId, null, 0L, triggerType, requestedBy, now, detail);
	}

	@Override
	@Transactional
	public boolean recordReconciliationPaidConfirmed(
			UUID tenantId,
			UUID reservationId,
			UUID lockToken,
			long expectedFenceVersion,
			String triggerType,
			UUID requestedBy,
			Instant now,
			String detail) {
		ReservationRow row = lockReservation(tenantId, reservationId).orElse(null);
		if (row == null || row.status() != ReservationStatus.ACTIVE) {
			return false;
		}
		if (!matchesReconciliationFence(row, lockToken, expectedFenceVersion)) {
			return false;
		}
		recordPaidConfirmedLocked(tenantId, row, triggerType, requestedBy, now, detail);
		return true;
	}

	@Override
	@Transactional
	public RecheckStartOutcome beginOrReplayRecheck(
			UUID tenantId,
			UUID reservationId,
			UUID actorUserId,
			String requestKey,
			String requestHash) {
		if (tenantId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin hộ kinh doanh.");
		}
		if (actorUserId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người thực hiện thao tác.");
		}
		String normalizedKey = OperationRequestSupport.normalizeRequestKey(requestKey);
		ReservationRow row = lockReservation(tenantId, reservationId)
				.orElseThrow(() -> InventoryException.notFound(
						"RESERVATION_NOT_FOUND", "Không tìm thấy giữ chỗ trong hộ kinh doanh."));
		Optional<ExistingOp> existingOpt = findOp(tenantId, InventoryOperationType.RECHECK_RESERVATION, normalizedKey);
		UUID operationId;
		ExistingOp existing = existingOpt.orElse(null);

		if (existing == null) {
			OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
					tenantId, InventoryOperationType.RECHECK_RESERVATION, normalizedKey,
					requestHash, actorUserId, OWNER_SOURCE_SERVICE, reservationId);
			if (!claim.claimed()) {
				return new RecheckStartOutcome.AlreadyDecided(
						objectMapper.readValue(claim.existingResultJson(), RecheckResult.class));
			}
			operationId = claim.operationId();
		} else {
			if (existing.actorUserId() == null || !existing.actorUserId().equals(actorUserId)) {
				throw InventoryException.forbidden(
						"IDEMPOTENCY_ACTOR_MISMATCH",
						"Khóa chống lặp không thuộc quyền truy cập của người dùng hiện tại.");
			}
			if (!Objects.equals(existing.requestHash(), requestHash)) {
				throw InventoryException.idempotencyConflict(
						"Nội dung yêu cầu không khớp với thao tác gốc của khóa chống lặp này.");
			}
			if ("SUCCEEDED".equals(existing.status())) {
				return new RecheckStartOutcome.AlreadyDecided(
						objectMapper.readValue(existing.resultJson(), RecheckResult.class));
			}
			if ("FAILED".equals(existing.status())) {
				throw InventoryException.conflict(
						"OPERATION_ALREADY_FAILED",
						"Thao tác trước đó với khóa này đã thất bại; hãy dùng khóa mới để thử lại.");
			}
			if (!"PROCESSING".equals(existing.status()) && !"NEEDS_RECONCILIATION".equals(existing.status())) {
				throw InventoryException.serviceUnavailable(
						"OPERATION_STATE_UNKNOWN", "Trạng thái thao tác không xác định.");
			}
			operationId = existing.operationId();
		}

		Instant lockNow = clock.instant();

		if (existing != null) {
			RecheckCheckpoint checkpoint = parseRecheckCheckpoint(existing.resultJson());
			if (checkpoint != null && checkpoint.httpOutcome() != null
					&& reservationId.equals(checkpoint.reservationId()) && row.orderId().equals(checkpoint.orderId())
					&& checkpoint.lockToken() != null
					&& matchesReconciliationFence(row, checkpoint.lockToken(), checkpoint.fenceVersion())) {
				VerificationOutcome savedOutcome = VerificationOutcome.valueOf(checkpoint.httpOutcome());
				return new RecheckStartOutcome.ResumeFinalize(
						row.orderId(), savedOutcome, checkpoint.lockToken(), checkpoint.fenceVersion(), checkpoint.detail());
			}
			if (row.status() != ReservationStatus.ACTIVE) {
				return new RecheckStartOutcome.ResumeFinalize(
						row.orderId(),
						VerificationOutcome.UNKNOWN,
						null,
						row.reconciliationFenceVersion(),
						"Giữ chỗ đã chuyển sang " + row.status() + " trước khi hoàn tất kiểm tra lại.");
			}
			if (row.reconciliationLockToken() != null
					&& row.reconciliationLockExpiresAt() != null
					&& row.reconciliationLockExpiresAt().isAfter(lockNow)) {
				throw InventoryException.inProgress("Thao tác kiểm tra lại với khóa chống lặp này đang được xử lý.");
			}
		}

		// D12-02: Only VERIFIED ACTIVE reservations that have reached/passed expiresAt may trigger manual recheck/close.
		if (row.status() != ReservationStatus.ACTIVE) {
			throw InventoryException.conflict(
					"RESERVATION_NOT_ACTIVE", "Giữ chỗ đã kết thúc (" + row.status() + "), không thể kiểm tra lại.");
		}
		if (row.priceVerificationStatus() != PriceVerificationStatus.VERIFIED) {
			throw InventoryException.conflict(
					"RESERVATION_NOT_VERIFIED",
					"Giữ chỗ đang chờ xác minh giá P15 (PENDING_POST_CHECK), không thể kiểm tra đóng thanh toán sớm.");
		}
		if (lockNow.isBefore(row.expiresAt())) {
			throw InventoryException.conflict(
					"RESERVATION_NOT_EXPIRED",
					"Giữ chỗ chưa hết hạn 10 phút (" + row.expiresAt() + "), không thể kiểm tra lại trước hạn.");
		}
		if (row.reconciliationLockToken() != null
				&& row.reconciliationLockExpiresAt() != null
				&& row.reconciliationLockExpiresAt().isAfter(lockNow)) {
			throw InventoryException.inProgress(
					"Giữ chỗ đang được tiến trình đối soát khác xử lý; vui lòng chờ hoàn tất.");
		}

		UUID lockToken = UUID.randomUUID();
		long nextFence = row.reconciliationFenceVersion() + 1;
		claimManualRecheckLeaseLocked(
				tenantId, reservationId, actorUserId, lockToken, nextFence,
				lockNow.plus(RECHECK_LEASE_DURATION), lockNow);
		if ("PAID_CONFIRMED".equals(row.lastReconciliationOutcome())) {
			String detail = "Đã xác nhận thanh toán, chờ xuất bán.";
			saveRecheckCheckpoint(tenantId, operationId, new RecheckCheckpoint(
					reservationId, row.orderId(), lockToken, nextFence, "PAID", detail), lockNow);
			return new RecheckStartOutcome.ResumeFinalize(row.orderId(), VerificationOutcome.PAID, lockToken, nextFence, detail);
		}
		saveRecheckCheckpoint(
				tenantId, operationId,
				new RecheckCheckpoint(reservationId, row.orderId(), lockToken, nextFence, null, null),
				lockNow);
		return new RecheckStartOutcome.Proceed(row.orderId(), lockToken, nextFence, row.attempts());
	}

	@Override
	@Transactional
	public void recordRecheckHttpOutcome(
			UUID tenantId,
			UUID reservationId,
			UUID actorUserId,
			String requestKey,
			VerificationOutcome outcome,
			UUID lockToken,
			long expectedFenceVersion,
			Instant now,
			String detail) {
		ReservationRow row = lockReservation(tenantId, reservationId)
				.orElseThrow(() -> InventoryException.notFound(
						"RESERVATION_NOT_FOUND", "Không tìm thấy giữ chỗ trong hộ kinh doanh."));
		ExistingOp op = findOp(tenantId, InventoryOperationType.RECHECK_RESERVATION, requestKey)
				.orElseThrow(JdbcReservationStore::staleRecheck);
		RecheckCheckpoint prev = requireCheckpoint(row, op, actorUserId, lockToken, expectedFenceVersion);
		if (prev.httpOutcome() != null || row.status() != ReservationStatus.ACTIVE
				|| !row.reconciliationLockExpiresAt().isAfter(clock.instant())) {
			throw staleRecheck();
		}
		UUID orderId = row.orderId();
		// Survive a crash before finalize, even if a different worker subsequently claims the lease.
		if (outcome == VerificationOutcome.PAID) {
			jdbc.sql("""
					UPDATE stock_reservations SET last_reconciliation_outcome = 'PAID_CONFIRMED',
					    requires_reconciliation = true WHERE tenant_id = :tenant AND reservation_id = :id
					""").param("tenant", tenantId).param("id", reservationId).update();
		}
		saveRecheckCheckpoint(
				tenantId,
				op.operationId(),
				new RecheckCheckpoint(reservationId, orderId, lockToken, expectedFenceVersion, outcome.name(), detail),
				now == null ? clock.instant() : now);
	}

	@Override
	@Transactional
	public RecheckResult finalizeRecheckOutcome(
			UUID tenantId,
			UUID reservationId,
			UUID actorUserId,
			String requestKey,
			VerificationOutcome outcome,
			Instant now,
			String detail) {
		return finalizeRecheckOutcome(
				tenantId, reservationId, actorUserId, requestKey, outcome, null, 0L, now, detail);
	}

	@Override
	@Transactional
	public RecheckResult finalizeRecheckOutcome(
			UUID tenantId,
			UUID reservationId,
			UUID actorUserId,
			String requestKey,
			VerificationOutcome outcome,
			UUID lockToken,
			long expectedFenceVersion,
			Instant now,
			String detail) {
		ReservationRow row = lockReservation(tenantId, reservationId)
				.orElseThrow(() -> InventoryException.notFound("RESERVATION_NOT_FOUND", "Không tìm thấy giữ chỗ."));
		ExistingOp op = findOp(tenantId, InventoryOperationType.RECHECK_RESERVATION, requestKey)
				.orElseThrow(() -> InventoryException.serviceUnavailable("OPERATION_MISSING", "Thiếu bản ghi thao tác kiểm tra lại."));
		if (!actorUserId.equals(op.actorUserId())) throw staleRecheck();
		if ("SUCCEEDED".equals(op.status())) {
			RecheckResult result = objectMapper.readValue(op.resultJson(), RecheckResult.class);
			if (!reservationId.equals(result.reservationId())) throw staleRecheck();
			return result;
		}
		if (row.status() == ReservationStatus.ACTIVE) {
			RecheckCheckpoint saved = requireCheckpoint(row, op, actorUserId, lockToken, expectedFenceVersion);
			if (!outcome.name().equals(saved.httpOutcome())) throw staleRecheck();
			detail = saved.detail();
		}
		Instant effectiveNow = clock.instant();

		UUID recId;
		String outcomeLabel;
		ReservationStatus finalStatus = row.status();
		boolean reqRec = row.requiresReconciliation();

		if (row.status() != ReservationStatus.ACTIVE) {
			recId = insertReconciliationRow(tenantId, reservationId, row.orderId(), "MANUAL_RECHECK",
					"UNKNOWN", "Giữ chỗ đã chuyển sang " + row.status() + " trước khi hoàn tất kiểm tra.", actorUserId, effectiveNow);
			outcomeLabel = "UNKNOWN";
		} else if ("PAID_CONFIRMED".equals(row.lastReconciliationOutcome()) && outcome != VerificationOutcome.PAID) {
			String guardDetail = "Giữ chỗ đã ghi nhận PAID_CONFIRMED trước đó; bỏ qua kết quả cũ (" + outcome + ") để không giải phóng sai hàng đã thanh toán.";
			recId = recordPaidConfirmedLocked(tenantId, row, "MANUAL_RECHECK", actorUserId, effectiveNow, guardDetail);
			outcomeLabel = "PAID_CONFIRMED";
			finalStatus = ReservationStatus.ACTIVE;
			reqRec = true;
		} else {
			switch (outcome) {
				case CLOSED_UNPAID -> {
					recId = expireActiveAndEnqueueOutbox(tenantId, row, effectiveNow, "MANUAL_RECHECK", actorUserId, detail);
					outcomeLabel = "CLOSED_UNPAID";
					finalStatus = ReservationStatus.EXPIRED;
					reqRec = false;
				}
				case PAID -> {
					recId = recordPaidConfirmedLocked(tenantId, row, "MANUAL_RECHECK", actorUserId, effectiveNow, detail);
					outcomeLabel = "PAID_CONFIRMED";
					finalStatus = ReservationStatus.ACTIVE;
					reqRec = true;
				}
				default -> {
					boolean overdueOver5m = !effectiveNow.isBefore(row.expiresAt().plus(Duration.ofMinutes(5)));
					Instant nextAttempt = overdueOver5m ? effectiveNow.plus(Duration.ofMinutes(5)) : effectiveNow.plusSeconds(30);
					recId = recordUnknownLocked(
							tenantId, row, "MANUAL_RECHECK", actorUserId, effectiveNow, nextAttempt, detail,
							overdueOver5m && row.reconciliationAlertedAt() == null, outcome == VerificationOutcome.UNKNOWN);
					outcomeLabel = "UNKNOWN";
					finalStatus = ReservationStatus.ACTIVE;
					reqRec = true;
				}
			}
		}

		RecheckResult result = new RecheckResult(
				recId, reservationId, row.orderId(), finalStatus, reqRec, outcomeLabel, detail, effectiveNow);
		Map<String, Object> stored = new LinkedHashMap<>();
		stored.put("resourceId", recId);
		stored.put("reconciliationId", recId);
		stored.put("reservationId", reservationId);
		stored.put("orderId", row.orderId());
		stored.put("reservationStatus", finalStatus.name());
		stored.put("requiresReconciliation", reqRec);
		stored.put("outcome", outcomeLabel);
		stored.put("detail", detail);
		stored.put("occurredAt", effectiveNow.toString());
		operations.markSucceeded(tenantId, op.operationId(), objectMapper.writeValueAsString(stored));
		return result;
	}

	@Override
	@Transactional
	public UUID recordLatePaymentAfterRelease(LatePaymentCommand cmd, Instant now) {
		ReservationRow row = lockReservation(cmd.tenantId(), cmd.reservationId())
				.filter(r -> cmd.orderId().equals(r.orderId()))
				.orElseThrow(() -> InventoryException.notFound("RESERVATION_NOT_FOUND", "Không tìm thấy giữ chỗ khớp đơn hàng."));
		if (row.status() != ReservationStatus.RELEASED && row.status() != ReservationStatus.EXPIRED) {
			throw InventoryException.conflict(
					"RESERVATION_NOT_RELEASED",
					"Chỉ ghi nhận cảnh báo thu muộn (R17) khi giữ chỗ đã RELEASED hoặc EXPIRED.");
		}

		String summaryJson = objectMapper.writeValueAsString(Map.of(
				"reservationId", cmd.reservationId(),
				"orderId", cmd.orderId(),
				"paymentId", cmd.paymentId(),
				"paidAt", cmd.paidAt().toString(),
				"reservationStatus", row.status().name(),
				"note", cmd.note() == null ? "" : cmd.note().trim()));

		Optional<UUID> insertedAlert = jdbc.sql("""
				INSERT INTO inventory_alerts (
				    tenant_id, alert_type, reference_type, reference_id, title,
				    payload, summary_payload, reason_code, status
				)
				VALUES (
				    :tenantId, 'LATE_PAYMENT_AFTER_RELEASE', 'RESERVATION', :refId,
				    'Cảnh báo thanh toán muộn sau khi nhả giữ chỗ',
				    CAST(:payload AS JSONB), CAST(:payload AS JSONB), 'LATE_PAYMENT_AFTER_RELEASE', 'UNREAD'
				)
				ON CONFLICT (tenant_id, alert_type, reference_id) DO NOTHING
				RETURNING alert_id
				""")
				.param("tenantId", cmd.tenantId())
				.param("refId", cmd.reservationId())
				.param("payload", summaryJson)
				.query(UUID.class)
				.optional();

		UUID alertId = insertedAlert.orElseGet(() -> jdbc.sql("""
				SELECT alert_id FROM inventory_alerts
				WHERE tenant_id = :tenantId
				  AND alert_type = 'LATE_PAYMENT_AFTER_RELEASE'
				  AND reference_id = :refId
				""")
				.param("tenantId", cmd.tenantId())
				.param("refId", cmd.reservationId())
				.query(UUID.class)
				.single());

		if (insertedAlert.isPresent()) {
			// D12-07 & R17: Keep terminal reservation out of active queue (requires_reconciliation = false)
			// while recording R17 alert + LATE_PAYMENT_ALERTED reconciliation evidence and preserving history.
			jdbc.sql("""
					UPDATE stock_reservations
					SET last_reconciliation_at = :now,
					    last_reconciliation_outcome = 'LATE_PAYMENT_ALERTED',
					    updated_at = :now
					WHERE tenant_id = :tenantId AND reservation_id = :reservationId
					""")
					.param("now", Timestamp.from(now))
					.param("tenantId", cmd.tenantId())
					.param("reservationId", cmd.reservationId())
					.update();

			insertReconciliationRow(
					cmd.tenantId(), cmd.reservationId(), cmd.orderId(),
					"LATE_PAYMENT", "LATE_PAYMENT_ALERTED",
					"Phát hiện thanh toán " + cmd.paymentId() + " sau khi giữ chỗ đã " + row.status() + ".",
					null, now);
		}
		return alertId;
	}

	@Override
	public Optional<OrderReservationLookupView> findByOrderId(UUID tenantId, UUID orderId) {
		Optional<ReservationRow> rowOpt = jdbc.sql("""
				SELECT tenant_id, reservation_id, order_id, status, price_verification_status,
				       requires_reconciliation, expires_at, committed_at, released_at,
				       release_reason_code, release_reason, reconciliation_alerted_at,
				       reserve_operation_id, reconciliation_lock_token, reconciliation_lock_expires_at,
				       reconciliation_fence_version, last_reconciliation_outcome, reconciliation_attempts
				FROM stock_reservations
				WHERE tenant_id = :tenantId AND order_id = :orderId
				ORDER BY created_at DESC, reservation_id DESC
				LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("orderId", orderId)
				.query(JdbcReservationStore::mapReservationRow)
				.optional();
		if (rowOpt.isEmpty()) {
			return Optional.empty();
		}
		ReservationRow row = rowOpt.get();
		List<ReservationItemView> items = loadItemsOrdered(tenantId, row.reservationId());
		List<SaleTransaction> sales = row.status() == ReservationStatus.COMMITTED
				? jdbc.sql("""
						SELECT operation_id, order_item_id, product_id, transaction_id
						FROM stock_transactions
						WHERE tenant_id=:tenant AND reservation_id=:id AND movement_type='SALE_OUT'
						ORDER BY order_item_id
						""").param("tenant", tenantId).param("id", row.reservationId())
						.query((rs, n) -> new SaleTransaction(rs.getObject(1, UUID.class),
								rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class))).list()
				: List.of();
		return Optional.of(new OrderReservationLookupView(
				row.reservationId(), row.orderId(), row.status(), row.priceVerificationStatus(),
				row.requiresReconciliation(), row.expiresAt(), row.committedAt(), row.releasedAt(),
				row.releaseReasonCode(), row.releaseReason(), items,
				sales.isEmpty() ? null : sales.getFirst().stockOperationId(), sales));
	}

	@Override
	@Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
	public ProductReservationsView findActiveProductReservations(UUID tenantId, UUID productId, Instant now) {
		BigDecimal reservedTotal = jdbc.sql("""
				SELECT reserved_quantity FROM inventory_balances
				WHERE tenant_id = :tenantId AND product_id = :productId
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query(BigDecimal.class)
				.optional()
				.orElseThrow(() -> InventoryException.notFound(
						"BALANCE_NOT_FOUND", "Không tìm thấy số dư tồn kho cho sản phẩm."));

		List<ActiveReservationLine> lines = jdbc.sql("""
				SELECT r.reservation_id, r.order_id, i.quantity, r.created_at, r.expires_at,
				       r.status, r.price_verification_status, r.requires_reconciliation
				FROM stock_reservations r
				JOIN stock_reservation_items i
				  ON i.tenant_id = r.tenant_id AND i.reservation_id = r.reservation_id
				WHERE r.tenant_id = :tenantId
				  AND i.product_id = :productId
				  AND r.status = 'ACTIVE'
				ORDER BY r.created_at ASC, r.reservation_id ASC
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query((rs, rowNum) -> new ActiveReservationLine(
						rs.getObject("reservation_id", UUID.class),
						rs.getObject("order_id", UUID.class),
						rs.getBigDecimal("quantity"),
						rs.getTimestamp("created_at").toInstant(),
						rs.getTimestamp("expires_at").toInstant(),
						ReservationStatus.valueOf(rs.getString("status")),
						PriceVerificationStatus.valueOf(rs.getString("price_verification_status")),
						rs.getBoolean("requires_reconciliation")))
				.list();

		return new ProductReservationsView(productId, reservedTotal, now, lines);
	}

	@Override
	public ReservationHistoryPage findReservationHistory(
			UUID tenantId,
			Instant from,
			Instant to,
			UUID productId,
			UUID orderId,
			String action,
			int page,
			int size) {
		int safePage = Math.max(0, page);
		int safeSize = size <= 0 ? 20 : Math.min(size, 100);
		StringBuilder where = new StringBuilder(" WHERE h.tenant_id = :tenantId ");
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("tenantId", tenantId);

		if (from != null) {
			where.append(" AND h.occurred_at >= :fromTs ");
			params.put("fromTs", Timestamp.from(from));
		}
		if (to != null) {
			where.append(" AND h.occurred_at <= :toTs ");
			params.put("toTs", Timestamp.from(to));
		}
		if (productId != null) {
			where.append(" AND h.product_id = :productId ");
			params.put("productId", productId);
		}
		if (orderId != null) {
			where.append(" AND r.order_id = :orderId ");
			params.put("orderId", orderId);
		}
		if (action != null && !action.isBlank()) {
			where.append(" AND h.action = :action ");
			params.put("action", action.trim().toUpperCase());
		}

		String countSql = "SELECT COUNT(*) FROM reservation_history h JOIN stock_reservations r "
				+ "ON r.tenant_id = h.tenant_id AND r.reservation_id = h.reservation_id" + where;
		var countSpec = jdbc.sql(countSql);
		for (var e : params.entrySet()) {
			countSpec = countSpec.param(e.getKey(), e.getValue());
		}
		long total = countSpec.query(Long.class).single();

		String dataSql = """
				SELECT h.history_id, h.reservation_id, r.order_id, h.product_id,
				       b.unit_code, b.quantity_scale, h.action, h.quantity_delta,
				       h.reserved_before, h.reserved_after, h.actor_user_id,
				       h.source_service, h.reason, h.occurred_at
				FROM reservation_history h
				JOIN stock_reservations r
				  ON r.tenant_id = h.tenant_id AND r.reservation_id = h.reservation_id
				LEFT JOIN inventory_balances b
				  ON b.tenant_id = h.tenant_id AND b.product_id = h.product_id
				""" + where + " ORDER BY h.occurred_at DESC, h.history_id DESC LIMIT :limit OFFSET :offset";
		var dataSpec = jdbc.sql(dataSql);
		for (var e : params.entrySet()) {
			dataSpec = dataSpec.param(e.getKey(), e.getValue());
		}
		List<ReservationHistoryItem> items = dataSpec
				.param("limit", safeSize)
				.param("offset", (long) safePage * safeSize)
				.query((rs, rowNum) -> new ReservationHistoryItem(
						rs.getObject("history_id", UUID.class),
						rs.getObject("reservation_id", UUID.class),
						rs.getObject("order_id", UUID.class),
						rs.getObject("product_id", UUID.class),
						null,
						null,
						rs.getString("unit_code"),
						(Integer) rs.getObject("quantity_scale"),
						rs.getString("action"),
						rs.getBigDecimal("quantity_delta"),
						rs.getBigDecimal("reserved_before"),
						rs.getBigDecimal("reserved_after"),
						rs.getObject("actor_user_id", UUID.class),
						rs.getString("source_service"),
						rs.getString("reason"),
						rs.getTimestamp("occurred_at").toInstant()))
				.list();

		int totalPages = total == 0 ? 0 : (int) ((total + safeSize - 1) / safeSize);
		return new ReservationHistoryPage(items, safePage, safeSize, total, totalPages);
	}

	@Override
	public ReconciliationQueuePage findReconciliations(UUID tenantId, int page, int size) {
		int safePage = Math.max(0, page);
		int safeSize = size <= 0 ? 20 : Math.min(size, 100);
		Instant now = clock.instant();

		long total = jdbc.sql("""
				SELECT COUNT(*) FROM stock_reservations r
				WHERE r.tenant_id = :tenantId
				  AND r.status = 'ACTIVE'
				  AND (r.requires_reconciliation = true
				       OR r.price_verification_status = 'PENDING_POST_CHECK')
				""")
				.param("tenantId", tenantId)
				.query(Long.class)
				.single();

		List<ReconciliationItemView> items = jdbc.sql("""
				SELECT r.reservation_id, r.order_id, r.status, r.price_verification_status,
				       r.requires_reconciliation, r.expires_at, r.last_reconciliation_at,
				       r.next_reconciliation_at, r.reconciliation_attempts, r.reconciliation_alerted_at,
				       rr.outcome AS last_outcome, rr.detail AS last_detail, rr.occurred_at AS last_checked_at
				FROM stock_reservations r
				LEFT JOIN LATERAL (
				    SELECT outcome, detail, occurred_at
				    FROM reservation_reconciliations rec
				    WHERE rec.tenant_id = r.tenant_id AND rec.reservation_id = r.reservation_id
				    ORDER BY rec.occurred_at DESC, rec.reconciliation_id DESC
				    LIMIT 1
				) rr ON true
				WHERE r.tenant_id = :tenantId
				  AND r.status = 'ACTIVE'
				  AND (r.requires_reconciliation = true
				       OR r.price_verification_status = 'PENDING_POST_CHECK')
				ORDER BY r.expires_at ASC
				LIMIT :limit OFFSET :offset
				""")
				.param("tenantId", tenantId)
				.param("limit", safeSize)
				.param("offset", (long) safePage * safeSize)
				.query((rs, rowNum) -> {
					ReservationStatus status = ReservationStatus.valueOf(rs.getString("status"));
					PriceVerificationStatus pvs = parsePriceVerificationStatus(rs.getString("price_verification_status"));
					Instant expiresAt = rs.getTimestamp("expires_at").toInstant();
					boolean canManualRecheck = status == ReservationStatus.ACTIVE
							&& pvs == PriceVerificationStatus.VERIFIED
							&& !now.isBefore(expiresAt);
					return new ReconciliationItemView(
							rs.getObject("reservation_id", UUID.class),
							rs.getObject("order_id", UUID.class),
							status,
							pvs,
							rs.getBoolean("requires_reconciliation"),
							expiresAt,
							toInstant(rs.getTimestamp("last_reconciliation_at")),
							toInstant(rs.getTimestamp("next_reconciliation_at")),
							rs.getInt("reconciliation_attempts"),
							toInstant(rs.getTimestamp("reconciliation_alerted_at")),
							rs.getString("last_outcome"),
							rs.getString("last_detail"),
							toInstant(rs.getTimestamp("last_checked_at")),
							canManualRecheck);
				})
				.list();

		int totalPages = total == 0 ? 0 : (int) ((total + safeSize - 1) / safeSize);
		return new ReconciliationQueuePage(items, safePage, safeSize, total, totalPages);
	}

	private void expirePendingLocked(UUID tenantId, ReservationRow row, UUID operationId, Instant now) {
		String reason = "Giữ chỗ hết hạn trong lúc đối chiếu giá sản phẩm.";
		decrementReservedAndLogHistory(tenantId, row.reservationId(), "EXPIRE", null, OWNER_SOURCE_SERVICE, reason, now);
		jdbc.sql("""
				UPDATE stock_reservations
				SET status = 'EXPIRED',
				    released_at = :now,
				    release_reason_code = 'EXPIRED',
				    release_reason = :reason,
				    requires_reconciliation = false,
				    next_reconciliation_at = NULL,
				    reconciliation_lock_token = NULL,
				    reconciliation_lock_owner = NULL,
				    reconciliation_lock_expires_at = NULL,
				    reconciliation_fence_version = reconciliation_fence_version + 1,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				""")
				.param("now", Timestamp.from(now))
				.param("reason", reason)
				.param("tenantId", tenantId)
				.param("reservationId", row.reservationId())
				.update();
		String failJson = objectMapper.writeValueAsString(Map.of(
				"resourceId", row.reservationId(),
				"reservationId", row.reservationId(),
				"orderId", row.orderId(),
				"errorCode", "RESERVATION_EXPIRED_DURING_VERIFICATION",
				"rejectionClass", RejectionClass.DEFINITIVE_BUSINESS_REJECTION.name()));
		markReserveOperationStatus(tenantId, operationId, "FAILED", failJson, reason, now);
	}

	private UUID expireActiveAndEnqueueOutbox(
			UUID tenantId, ReservationRow row, Instant now, String triggerType, UUID requestedBy, String detail) {
		decrementReservedAndLogHistory(
				tenantId, row.reservationId(), "EXPIRE", requestedBy, OWNER_SOURCE_SERVICE, detail, now);
		jdbc.sql("""
				UPDATE stock_reservations
				SET status = 'EXPIRED',
				    released_at = :now,
				    release_reason_code = 'EXPIRED',
				    release_reason = :detail,
				    requires_reconciliation = false,
				    last_reconciliation_at = :now,
				    next_reconciliation_at = NULL,
				    reconciliation_attempts = reconciliation_attempts + 1,
				    reconciliation_lock_token = NULL,
				    reconciliation_lock_owner = NULL,
				    reconciliation_lock_expires_at = NULL,
				    reconciliation_fence_version = reconciliation_fence_version + 1,
				    last_reconciliation_outcome = 'CLOSED_UNPAID',
				    updated_at = :now
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				""")
				.param("now", Timestamp.from(now))
				.param("detail", detail)
				.param("tenantId", tenantId)
				.param("reservationId", row.reservationId())
				.update();

		UUID recId = insertReconciliationRow(
				tenantId, row.reservationId(), row.orderId(), triggerType, "CLOSED_UNPAID", detail, requestedBy, now);
		String outboxJson = objectMapper.writeValueAsString(Map.of(
				"tenantId", tenantId,
				"reservationId", row.reservationId(),
				"orderId", row.orderId(),
				"expiredAt", now.toString(),
				"reasonCode", "EXPIRED"));
		outboxStore.enqueue(tenantId, "RESERVATION_EXPIRED", 1, "RESERVATION", row.reservationId(), outboxJson);
		return recId;
	}

	private UUID recordPaidConfirmedLocked(
			UUID tenantId, ReservationRow row, String triggerType, UUID requestedBy, Instant now, String detail) {
		jdbc.sql("""
				UPDATE stock_reservations
				SET requires_reconciliation = true,
				    last_reconciliation_at = :now,
				    next_reconciliation_at = :nextAt,
				    reconciliation_attempts = reconciliation_attempts + 1,
				    reconciliation_lock_token = NULL,
				    reconciliation_lock_owner = NULL,
				    reconciliation_lock_expires_at = NULL,
				    reconciliation_fence_version = reconciliation_fence_version + 1,
				    last_reconciliation_outcome = 'PAID_CONFIRMED',
				    updated_at = :now
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				""")
				.param("now", Timestamp.from(now))
				.param("nextAt", Timestamp.from(now.plus(Duration.ofMinutes(5))))
				.param("tenantId", tenantId)
				.param("reservationId", row.reservationId())
				.update();
		return insertReconciliationRow(
				tenantId, row.reservationId(), row.orderId(), triggerType, "PAID_CONFIRMED", detail, requestedBy, now);
	}

	private UUID recordUnknownLocked(
			UUID tenantId,
			ReservationRow row,
			String triggerType,
			UUID requestedBy,
			Instant now,
			Instant nextAttemptAt,
			String detail,
			boolean createOverdueAlert, boolean completedAttempt) {
		boolean shouldAlert = createOverdueAlert && row.reconciliationAlertedAt() == null;
		if (shouldAlert) {
			String payload = objectMapper.writeValueAsString(Map.of(
					"reservationId", row.reservationId(),
					"orderId", row.orderId(),
					"expiresAt", row.expiresAt().toString(),
					"detectedAt", now.toString()));
			jdbc.sql("""
					INSERT INTO inventory_alerts (
					    tenant_id, alert_type, reference_type, reference_id, title,
					    payload, summary_payload, reason_code, status
					)
					VALUES (
					    :tenantId, 'RECONCILIATION_OVERDUE', 'RESERVATION', :refId,
					    'Cảnh báo giữ hàng quá hạn chưa thể đối soát',
					    CAST(:payload AS JSONB), CAST(:payload AS JSONB), 'RECONCILIATION_OVERDUE', 'UNREAD'
					)
					ON CONFLICT (tenant_id, alert_type, reference_id) DO NOTHING
					""")
					.param("tenantId", tenantId)
					.param("refId", row.reservationId())
					.param("payload", payload)
					.update();
		}

		jdbc.sql("""
				UPDATE stock_reservations
				SET requires_reconciliation = true,
				    last_reconciliation_at = :now,
				    next_reconciliation_at = :nextAt,
				    reconciliation_attempts = reconciliation_attempts + :increment,
				    reconciliation_alerted_at = CASE WHEN :shouldAlert THEN COALESCE(reconciliation_alerted_at, :now) ELSE reconciliation_alerted_at END,
				    reconciliation_lock_token = NULL,
				    reconciliation_lock_owner = NULL,
				    reconciliation_lock_expires_at = NULL,
				    reconciliation_fence_version = reconciliation_fence_version + 1,
				    last_reconciliation_outcome = 'UNKNOWN',
				    updated_at = :now
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				""")
				.param("now", Timestamp.from(now))
				.param("nextAt", Timestamp.from(nextAttemptAt))
				.param("increment", completedAttempt ? 1 : 0)
				.param("shouldAlert", shouldAlert)
				.param("tenantId", tenantId)
				.param("reservationId", row.reservationId())
				.update();

		// K18 records each unresolved check without changing stock or extending the deadline.
		jdbc.sql("""
				INSERT INTO reservation_history (
				    tenant_id, reservation_id, product_id, action, quantity_delta,
				    reserved_before, reserved_after, actor_user_id, source_service, reason, occurred_at
				)
				SELECT i.tenant_id, i.reservation_id, i.product_id, 'RECONCILE', 0,
				       b.reserved_quantity, b.reserved_quantity, :actor, :source, :detail, :now
				FROM stock_reservation_items i
				JOIN inventory_balances b USING (tenant_id, product_id)
				WHERE i.tenant_id = :tenant AND i.reservation_id = :reservation
				""")
				.param("tenant", tenantId)
				.param("reservation", row.reservationId())
				.param("actor", requestedBy)
				.param("source", DEFAULT_SOURCE_SERVICE)
				.param("detail", detail)
				.param("now", Timestamp.from(now))
				.update();

		return insertReconciliationRow(
				tenantId, row.reservationId(), row.orderId(), triggerType, "UNKNOWN", detail, requestedBy, now);
	}

	private void decrementReservedAndLogHistory(
			UUID tenantId,
			UUID reservationId,
			String action,
			UUID actorUserId,
			String sourceService,
			String reason,
			Instant now) {
		List<ReservationItemView> items = loadItemsOrdered(tenantId, reservationId);
		List<UUID> sortedPids = items.stream().map(ReservationItemView::productId).distinct().sorted().toList();
		Map<UUID, LockedBal> balMap = lockBalancesOrdered(tenantId, sortedPids);
		for (ReservationItemView item : items) {
			LockedBal bal = balMap.get(item.productId());
			if (bal == null || bal.reserved().compareTo(item.quantity()) < 0) {
				throw InventoryException.conflict(
						"RESERVED_BALANCE_UNDERFLOW", "Số dư đang giữ không đủ để giải phóng giữ chỗ.");
			}
			BigDecimal rBefore = bal.reserved();
			BigDecimal rAfter = rBefore.subtract(item.quantity());
			jdbc.sql("""
					UPDATE inventory_balances
					SET reserved_quantity = :rAfter, version = version + 1, updated_at = :now
					WHERE tenant_id = :tenantId AND product_id = :productId
					""")
					.param("rAfter", rAfter)
					.param("now", Timestamp.from(now))
					.param("tenantId", tenantId)
					.param("productId", item.productId())
					.update();
			balMap.put(item.productId(), bal.withReserved(rAfter));
			insertReservationHistory(
					tenantId, reservationId, item.productId(), action,
					item.quantity().negate(), rBefore, rAfter, actorUserId, sourceService, reason, now);
		}
	}

	private void insertReservationHistory(
			UUID tenantId,
			UUID reservationId,
			UUID productId,
			String action,
			BigDecimal quantityDelta,
			BigDecimal reservedBefore,
			BigDecimal reservedAfter,
			UUID actorUserId,
			String sourceService,
			String reason,
			Instant occurredAt) {
		jdbc.sql("""
				INSERT INTO reservation_history (
				    tenant_id, reservation_id, product_id, action, quantity_delta,
				    reserved_before, reserved_after, actor_user_id, source_service, reason, occurred_at
				)
				VALUES (
				    :tenantId, :reservationId, :productId, :action, :delta,
				    :rBefore, :rAfter, :actorUserId, :sourceService, :reason, :occurredAt
				)
				""")
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.param("productId", productId)
				.param("action", action)
				.param("delta", quantityDelta)
				.param("rBefore", reservedBefore)
				.param("rAfter", reservedAfter)
				.param("actorUserId", actorUserId)
				.param("sourceService", sourceService == null ? DEFAULT_SOURCE_SERVICE : sourceService)
				.param("reason", reason)
				.param("occurredAt", Timestamp.from(occurredAt))
				.update();
	}

	private UUID insertReconciliationRow(
			UUID tenantId,
			UUID reservationId,
			UUID orderId,
			String triggerType,
			String outcome,
			String detail,
			UUID requestedBy,
			Instant occurredAt) {
		return jdbc.sql("""
				INSERT INTO reservation_reconciliations (
				    tenant_id, reservation_id, order_id, trigger_type, outcome, detail, requested_by, occurred_at
				)
				VALUES (
				    :tenantId, :reservationId, :orderId, :triggerType, :outcome, :detail, :requestedBy, :occurredAt
				)
				RETURNING reconciliation_id
				""")
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.param("orderId", orderId)
				.param("triggerType", triggerType)
				.param("outcome", outcome)
				.param("detail", detail)
				.param("requestedBy", requestedBy)
				.param("occurredAt", Timestamp.from(occurredAt))
				.query(UUID.class)
				.single();
	}

	private Map<UUID, LockedBal> lockBalancesOrdered(UUID tenantId, List<UUID> sortedProductIds) {
		Map<UUID, LockedBal> map = new LinkedHashMap<>();
		for (UUID productId : sortedProductIds) {
			jdbc.sql("""
					SELECT product_id, on_hand_quantity, reserved_quantity, available_quantity
					FROM inventory_balances
					WHERE tenant_id = :tenantId AND product_id = :productId
					FOR UPDATE
					""")
					.param("tenantId", tenantId)
					.param("productId", productId)
					.query((rs, rowNum) -> new LockedBal(
							rs.getObject("product_id", UUID.class),
							rs.getBigDecimal("on_hand_quantity"),
							rs.getBigDecimal("reserved_quantity"),
							rs.getBigDecimal("available_quantity")))
					.optional()
					.ifPresent(b -> map.put(productId, b));
		}
		return map;
	}

	private Optional<ReservationRow> lockReservation(UUID tenantId, UUID reservationId) {
		return jdbc.sql("""
				SELECT tenant_id, reservation_id, order_id, status, price_verification_status,
				       requires_reconciliation, expires_at, committed_at, released_at,
				       release_reason_code, release_reason, reconciliation_alerted_at,
				       reserve_operation_id, reconciliation_lock_token, reconciliation_lock_expires_at,
				       reconciliation_fence_version, last_reconciliation_outcome, reconciliation_attempts
				FROM stock_reservations
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.query(JdbcReservationStore::mapReservationRow)
				.optional();
	}

	private Optional<ReservationRow> findReservationByReserveOp(UUID tenantId, UUID reserveOpId) {
		return jdbc.sql("""
				SELECT tenant_id, reservation_id, order_id, status, price_verification_status,
				       requires_reconciliation, expires_at, committed_at, released_at,
				       release_reason_code, release_reason, reconciliation_alerted_at,
				       reserve_operation_id, reconciliation_lock_token, reconciliation_lock_expires_at,
				       reconciliation_fence_version, last_reconciliation_outcome, reconciliation_attempts
				FROM stock_reservations
				WHERE tenant_id = :tenantId AND reserve_operation_id = :opId
				LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("opId", reserveOpId)
				.query(JdbcReservationStore::mapReservationRow)
				.optional();
	}

	private static boolean matchesReconciliationFence(ReservationRow row, UUID lockToken, long expectedFenceVersion) {
		if (lockToken == null) {
			return true;
		}
		return Objects.equals(row.reconciliationLockToken(), lockToken)
				&& row.reconciliationFenceVersion() == expectedFenceVersion;
	}

	private void claimManualRecheckLeaseLocked(
			UUID tenantId,
			UUID reservationId,
			UUID actorUserId,
			UUID lockToken,
			long nextFence,
			Instant leaseExpiresAt,
			Instant now) {
		jdbc.sql("""
				UPDATE stock_reservations
				SET reconciliation_lock_token = :lockToken,
				    reconciliation_lock_owner = :lockOwner,
				    reconciliation_lock_expires_at = :leaseExpiresAt,
				    reconciliation_fence_version = :nextFence,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				""")
				.param("lockToken", lockToken)
				.param("lockOwner", "manual:" + actorUserId)
				.param("leaseExpiresAt", Timestamp.from(leaseExpiresAt))
				.param("nextFence", nextFence)
				.param("now", Timestamp.from(now))
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.update();
	}

	private void releaseReconciliationLeaseLocked(UUID tenantId, UUID reservationId, Instant now) {
		jdbc.sql("""
				UPDATE stock_reservations
				SET reconciliation_lock_token = NULL,
				    reconciliation_lock_owner = NULL,
				    reconciliation_lock_expires_at = NULL,
				    reconciliation_fence_version = reconciliation_fence_version + 1,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				""")
				.param("now", Timestamp.from(now))
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.update();
	}

	private static InventoryException staleRecheck() {
		return InventoryException.conflict("RECONCILIATION_LEASE_EXPIRED", "Phiên kiểm tra đã bị thay thế hoặc không còn hợp lệ.");
	}

	private RecheckCheckpoint requireCheckpoint(ReservationRow row, ExistingOp op, UUID actor, UUID token, long fence) {
		RecheckCheckpoint saved = parseRecheckCheckpoint(op.resultJson());
		if (!"PROCESSING".equals(op.status()) || !actor.equals(op.actorUserId()) || saved == null
				|| !row.reservationId().equals(saved.reservationId()) || !row.orderId().equals(saved.orderId())
				|| token == null || !token.equals(saved.lockToken()) || fence != saved.fenceVersion()
				|| !matchesReconciliationFence(row, token, fence)) {
			throw staleRecheck();
		}
		return saved;
	}

	private void saveRecheckCheckpoint(UUID tenantId, UUID operationId, RecheckCheckpoint checkpoint, Instant now) {
		int changed = jdbc.sql("""
				UPDATE operation_requests
				SET result_data = CAST(:resultJson AS JSONB), updated_at = :now
				WHERE tenant_id = :tenantId AND operation_id = :opId AND status = 'PROCESSING'
				""")
				.param("resultJson", objectMapper.writeValueAsString(checkpoint))
				.param("now", Timestamp.from(now))
				.param("tenantId", tenantId)
				.param("opId", operationId)
				.update();
		if (changed != 1) throw staleRecheck();
	}

	private RecheckCheckpoint parseRecheckCheckpoint(String json) {
		if (json == null || json.isBlank()) {
			return null;
		}
		try {
			return objectMapper.readValue(json, RecheckCheckpoint.class);
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	private Optional<PendingPostCheckRecord> findPendingByOperationId(UUID tenantId, UUID operationId) {
		return jdbc.sql("""
				SELECT tenant_id, reservation_id, order_id, reserve_operation_id,
				       expires_at, created_at, expected_price_snapshot::text AS snapshot_json
				FROM stock_reservations
				WHERE tenant_id = :tenantId
				  AND reserve_operation_id = :opId
				  AND status = 'ACTIVE'
				  AND price_verification_status = 'PENDING_POST_CHECK'
				LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("opId", operationId)
				.query((rs, rowNum) -> {
					String rawSnap = rs.getString("snapshot_json");
					List<ExpectedPriceItem> items = rawSnap == null || rawSnap.isBlank()
							? List.of()
							: objectMapper.readValue(rawSnap, new TypeReference<>() {});
					return new PendingPostCheckRecord(
							rs.getObject("tenant_id", UUID.class),
							rs.getObject("reservation_id", UUID.class),
							rs.getObject("order_id", UUID.class),
							rs.getObject("reserve_operation_id", UUID.class),
							rs.getTimestamp("expires_at").toInstant(),
							rs.getTimestamp("created_at").toInstant(),
							items);
				})
				.optional();
	}

	private List<ReservationItemView> loadItemsOrdered(UUID tenantId, UUID reservationId) {
		return jdbc.sql("""
				SELECT reservation_item_id, order_item_id, product_id, quantity
				FROM stock_reservation_items
				WHERE tenant_id = :tenantId AND reservation_id = :reservationId
				ORDER BY product_id ASC, reservation_item_id ASC
				""")
				.param("tenantId", tenantId)
				.param("reservationId", reservationId)
				.query((rs, rowNum) -> new ReservationItemView(
						rs.getObject("reservation_item_id", UUID.class),
						rs.getObject("order_item_id", UUID.class),
						rs.getObject("product_id", UUID.class),
						rs.getBigDecimal("quantity")))
				.list();
	}

	private Optional<ExistingOp> findOp(UUID tenantId, InventoryOperationType opType, String requestKey) {
		return jdbc.sql("""
				SELECT operation_id, request_hash, actor_user_id, source_service, status,
				       result_data::text AS result_json, error_message
				FROM operation_requests
				WHERE tenant_id = :tenantId AND operation_type = :opType AND request_key = :requestKey
				""")
				.param("tenantId", tenantId)
				.param("opType", opType.name())
				.param("requestKey", requestKey)
				.query((rs, rowNum) -> new ExistingOp(
						rs.getObject("operation_id", UUID.class),
						rs.getString("request_hash"),
						rs.getObject("actor_user_id", UUID.class),
						rs.getString("source_service"),
						rs.getString("status"),
						rs.getString("result_json"),
						rs.getString("error_message")))
				.optional();
	}

	private void markReserveOperationStatus(
			UUID tenantId,
			UUID operationId,
			String targetStatus,
			String resultJson,
			String errorMessage,
			Instant now) {
		jdbc.sql("""
				UPDATE operation_requests
				SET status = :targetStatus,
				    result_data = CAST(:resultJson AS JSONB),
				    error_message = :errorMessage,
				    updated_at = :now
				WHERE tenant_id = :tenantId
				  AND operation_type = 'RESERVE_ORDER'
				  AND request_key = :requestKey
				  AND status = 'PROCESSING'
				""")
				.param("targetStatus", targetStatus)
				.param("resultJson", resultJson)
				.param("errorMessage", errorMessage)
				.param("now", Timestamp.from(now))
				.param("tenantId", tenantId)
				.param("requestKey", operationId.toString())
				.update();
	}

	private InventoryException reconstructReserveFailure(String resultJson, String errorMessage) {
		if (resultJson != null && !resultJson.isBlank()) {
			try {
				StoredReserveFailure fail = objectMapper.readValue(resultJson, StoredReserveFailure.class);
				String code = fail.errorCode() != null ? fail.errorCode() : "OPERATION_ALREADY_FAILED";
				String msg = errorMessage != null ? errorMessage : "Thao tác giữ hàng trước đó đã thất bại.";
				if (fail.lineErrors() != null && !fail.lineErrors().isEmpty()) {
					return InventoryException.conflictLines(code, msg, fail.lineErrors());
				}
				return InventoryException.conflict(code, msg);
			} catch (RuntimeException ignored) {
				// fallback below
			}
		}
		return InventoryException.conflict(
				"OPERATION_ALREADY_FAILED",
				errorMessage != null ? errorMessage : "Thao tác giữ hàng trước đó đã thất bại.");
	}

	private static String detectMismatch(List<ReservationItemView> heldItems, List<IssueLineInput> requestedItems) {
		if (heldItems.size() != requestedItems.size()) {
			return "Số lượng dòng hàng xuất bán (" + requestedItems.size()
					+ ") không khớp với bản ghi giữ chỗ (" + heldItems.size() + ").";
		}
		Map<UUID, ReservationItemView> byOrderItem = new HashMap<>();
		Set<UUID> heldProducts = new HashSet<>();
		for (ReservationItemView h : heldItems) {
			if (byOrderItem.put(h.orderItemId(), h) != null) {
				return "Bản ghi giữ chỗ gốc chứa trùng lặp orderItemId " + h.orderItemId() + ".";
			}
			heldProducts.add(h.productId());
		}
		Set<UUID> seenOrderItems = new HashSet<>();
		Set<UUID> seenProducts = new HashSet<>();
		for (IssueLineInput req : requestedItems) {
			if (!seenOrderItems.add(req.orderItemId())) {
				return "Yêu cầu xuất bán chứa trùng lặp orderItemId " + req.orderItemId() + ".";
			}
			if (!seenProducts.add(req.productId())) {
				return "Yêu cầu xuất bán chứa trùng lặp sản phẩm " + req.productId() + ".";
			}
			ReservationItemView match = byOrderItem.get(req.orderItemId());
			if (match == null) {
				return "Thiếu dòng orderItemId " + req.orderItemId() + " trong giữ chỗ gốc.";
			}
			if (!match.productId().equals(req.productId())) {
				return "Sai productId cho orderItemId " + req.orderItemId() + ".";
			}
			if (match.quantity().compareTo(req.quantity()) != 0) {
				return "Sai số lượng xuất bán cho sản phẩm " + req.productId()
						+ " (giữ: " + match.quantity() + ", xuất: " + req.quantity() + ").";
			}
		}
		if (seenOrderItems.size() != byOrderItem.size() || !seenProducts.equals(heldProducts)) {
			return "Danh sách sản phẩm xuất bán không khớp đầy đủ với bản ghi giữ chỗ gốc.";
		}
		return null;
	}

	private static DueReservationRecord mapDueReservationRecord(java.sql.ResultSet rs, int rowNum)
			throws java.sql.SQLException {
		return new DueReservationRecord(
				rs.getObject("tenant_id", UUID.class),
				rs.getObject("reservation_id", UUID.class),
				rs.getObject("order_id", UUID.class),
				rs.getTimestamp("expires_at").toInstant(),
				toInstant(rs.getTimestamp("last_reconciliation_at")),
				toInstant(rs.getTimestamp("next_reconciliation_at")),
				rs.getInt("reconciliation_attempts"),
				toInstant(rs.getTimestamp("reconciliation_alerted_at")),
				rs.getTimestamp("created_at").toInstant(),
				rs.getObject("reconciliation_lock_token", UUID.class),
				rs.getLong("reconciliation_fence_version"),
				rs.getString("last_reconciliation_outcome"));
	}

	private static PriceVerificationStatus parsePriceVerificationStatus(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		return PriceVerificationStatus.valueOf(raw.trim());
	}

	private static ReservationRow mapReservationRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
		String rawReasonCode = rs.getString("release_reason_code");
		ReleaseReasonCode code = null;
		if (rawReasonCode != null && !rawReasonCode.isBlank()) {
			try {
				code = ReleaseReasonCode.valueOf(rawReasonCode.trim());
			} catch (IllegalArgumentException ignored) {
				code = null;
			}
		}
		return new ReservationRow(
				rs.getObject("tenant_id", UUID.class),
				rs.getObject("reservation_id", UUID.class),
				rs.getObject("order_id", UUID.class),
				ReservationStatus.valueOf(rs.getString("status")),
				parsePriceVerificationStatus(rs.getString("price_verification_status")),
				rs.getBoolean("requires_reconciliation"),
				rs.getTimestamp("expires_at").toInstant(),
				toInstant(rs.getTimestamp("committed_at")),
				toInstant(rs.getTimestamp("released_at")),
				code,
				rs.getString("release_reason"),
				toInstant(rs.getTimestamp("reconciliation_alerted_at")),
				rs.getObject("reserve_operation_id", UUID.class),
				rs.getObject("reconciliation_lock_token", UUID.class),
				toInstant(rs.getTimestamp("reconciliation_lock_expires_at")),
				rs.getLong("reconciliation_fence_version"),
				rs.getString("last_reconciliation_outcome"), rs.getInt("reconciliation_attempts"));
	}

	private static Instant toInstant(Timestamp ts) {
		return ts == null ? null : ts.toInstant();
	}

	private record LockedBal(UUID productId, BigDecimal onHand, BigDecimal reserved, BigDecimal available) {
		LockedBal withReserved(BigDecimal nextReserved) {
			return new LockedBal(productId, onHand, nextReserved, onHand.subtract(nextReserved));
		}
	}

	private record ReservationRow(
			UUID tenantId,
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
			Instant reconciliationAlertedAt,
			UUID reserveOperationId,
			UUID reconciliationLockToken,
			Instant reconciliationLockExpiresAt,
			long reconciliationFenceVersion,
			String lastReconciliationOutcome, int attempts) {
	}

	private record ExistingOp(
			UUID operationId,
			String requestHash,
			UUID actorUserId,
			String sourceService,
			String status,
			String resultJson,
			String errorMessage) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record RecheckCheckpoint(
			UUID reservationId,
			UUID orderId,
			UUID lockToken,
			long fenceVersion,
			String httpOutcome,
			String detail) {
	}

	private record StoredReserveFailure(
			String errorCode,
			String rejectionClass,
			List<LineError> lineErrors) {
	}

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
				h.createdAt(), h.committedAt(), h.releasedAt(), h.releaseReason(), loadItemsOrdered(tenantId, reservationId).stream()
						.map(i -> new ReservationLine(i.orderItemId(), i.productId(), i.quantity(), null, null, null, null)).toList()));
	}

	@Override
	@Transactional
	public ReservationView guarantee(GuaranteeCommand cmd) {
		var row = lockReservation(cmd.tenantId(), cmd.reservationId())
				.orElseThrow(() -> InventoryException.notFound("RESERVATION_NOT_FOUND", "Không tìm thấy giữ hàng."));
		if (!row.orderId().equals(cmd.orderId())) {
			throw InventoryException.conflict("ORDER_MISMATCH", "Giữ hàng thuộc đơn khác.");
		}
		if (row.status() != ReservationStatus.ACTIVE || row.priceVerificationStatus() != PriceVerificationStatus.VERIFIED
				|| !clock.instant().isBefore(row.expiresAt()) || row.requiresReconciliation()
				|| row.reconciliationLockToken() != null || row.lastReconciliationOutcome() != null) {
			throw InventoryException.conflict("RESERVATION_NOT_ACTIVE", "Giữ hàng không đủ điều kiện thu tiền.");
		}
		// A cash claim supersedes QR. A stale QR retry must not downgrade cash protection.
		int written = jdbc.sql("""
				INSERT INTO operation_requests AS o
				    (tenant_id, operation_type, request_key, request_hash, actor_user_id, source_service, status, result_data)
				VALUES (:tenant, 'GUARANTEE_RESERVATION', :key,
				    encode(sha256(convert_to(:key, 'UTF8')), 'hex'), :actor, :source, 'SUCCEEDED', CAST(:data AS jsonb))
				ON CONFLICT (tenant_id, operation_type, request_key) DO UPDATE
				SET source_service=excluded.source_service, result_data=excluded.result_data,
				    actor_user_id=excluded.actor_user_id, updated_at=clock_timestamp()
				WHERE o.status='SUCCEEDED' AND o.source_service='order-service'
				""").param("tenant", cmd.tenantId()).param("key", cmd.reservationId().toString())
				.param("actor", cmd.actorUserId()).param("source", cmd.sourceService())
				.param("data", objectMapper.writeValueAsString(Map.of("reservationId", cmd.reservationId(),
						"orderId", cmd.orderId(), "paymentOperationId", cmd.operationId(), "guaranteedAt", clock.instant())))
				.update();
		var view = find(cmd.tenantId(), cmd.reservationId()).orElseThrow();
		if (!view.guaranteed() || (written == 0 && !"payment-service".equals(cmd.sourceService()))) {
			throw InventoryException.conflict("GUARANTEE_CONFLICT", "Đã có lượt thu tiền khác.");
		}
		return view;
	}
}
