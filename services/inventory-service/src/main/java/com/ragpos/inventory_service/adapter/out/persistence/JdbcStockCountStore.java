package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.ReturnIncidentLinkPort;
import com.ragpos.inventory_service.application.port.out.StockCountStore;
import com.ragpos.inventory_service.domain.model.AdjustmentStatus;
import com.ragpos.inventory_service.domain.model.CountSessionStatus;
import com.ragpos.inventory_service.domain.model.DiscrepancyReason;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.StockCountPolicy;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * PostgreSQL-backed stock count session store (Plan 04 Tasks 2 & 3).
 * Uses inventory_balances row locks to serialize open-vs-voucher operations (TOCTOU safe)
 * and sealed outcomes so EXPIRED transitions commit even when callers receive HTTP 409 (F13).
 */
@Repository
public class JdbcStockCountStore implements StockCountStore {

	private static final String SOURCE_SERVICE = "inventory-service";

	private final JdbcClient jdbc;
	private final OperationRequestSupport operations;
	private final ObjectMapper objectMapper;
	private final Clock clock;
	private final ReturnIncidentLinkPort returnIncidents;

	@Autowired
	public JdbcStockCountStore(
			JdbcClient jdbc,
			OperationRequestSupport operations,
			ObjectMapper objectMapper,
			ObjectProvider<Clock> clockProvider,
			ObjectProvider<ReturnIncidentLinkPort> returnIncidentsProvider) {
		this(
				jdbc,
				operations,
				objectMapper,
				clockProvider.getIfAvailable(Clock::systemUTC),
				returnIncidentsProvider.getIfAvailable(FailClosedReturnIncidentLinkPort::new));
	}

	public JdbcStockCountStore(
			JdbcClient jdbc,
			OperationRequestSupport operations,
			ObjectMapper objectMapper,
			Clock clock) {
		this(jdbc, operations, objectMapper, clock, new FailClosedReturnIncidentLinkPort());
	}

	public JdbcStockCountStore(
			JdbcClient jdbc,
			OperationRequestSupport operations,
			ObjectMapper objectMapper,
			Clock clock,
			ReturnIncidentLinkPort returnIncidents) {
		this.jdbc = jdbc;
		this.operations = operations;
		this.objectMapper = objectMapper;
		this.clock = clock;
		this.returnIncidents = returnIncidents;
	}

	@Override
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public int expireOverdueForProductOrActor(UUID tenantId, UUID productId, UUID actorUserId, Instant fallbackNow) {
		Instant now = clock.instant();
		Timestamp nowTs = Timestamp.from(now);
		return jdbc.sql("""
				WITH due AS (
				    SELECT tenant_id, session_id
				    FROM stock_count_sessions
				    WHERE tenant_id = :tenantId
				      AND status = 'OPEN'
				      AND expires_at <= :now
				      AND (product_id = :productId OR counted_by = :actorId)
				    ORDER BY expires_at ASC
				    FOR UPDATE
				)
				UPDATE stock_count_sessions s
				SET status = 'EXPIRED',
				    closed_at = s.expires_at,
				    updated_at = :now
				FROM due d
				WHERE s.tenant_id = d.tenant_id
				  AND s.session_id = d.session_id
				  AND s.status = 'OPEN'
				""")
				.param("tenantId", tenantId)
				.param("now", nowTs)
				.param("productId", productId)
				.param("actorId", actorUserId)
				.update();
	}

	@Override
	@Transactional
	public int expireOverdueSessions(Instant fallbackNow, int batchSize) {
		Instant now = clock.instant();
		Timestamp nowTs = Timestamp.from(now);
		return jdbc.sql("""
				WITH due AS (
				    SELECT tenant_id, session_id
				    FROM stock_count_sessions
				    WHERE status = 'OPEN'
				      AND expires_at <= :now
				    ORDER BY expires_at ASC
				    FOR UPDATE SKIP LOCKED
				    LIMIT :batchSize
				)
				UPDATE stock_count_sessions s
				SET status = 'EXPIRED',
				    closed_at = s.expires_at,
				    updated_at = :now
				FROM due d
				WHERE s.tenant_id = d.tenant_id
				  AND s.session_id = d.session_id
				  AND s.status = 'OPEN'
				""")
				.param("now", nowTs)
				.param("batchSize", batchSize)
				.update();
	}

	@Override
	@Transactional
	public CountSessionView openSession(OpenPersistenceCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				cmd.tenantId(), InventoryOperationType.OPEN_COUNT_SESSION, cmd.requestKey(), cmd.requestHash(),
				cmd.actorUserId(), SOURCE_SERVICE, cmd.productId());
		if (!claim.claimed()) {
			return readStored(claim.existingResultJson());
		}

		// Serialize with stock-in/stock-out/compensation & other openers on the same product row lock.
		// Never fabricate a zero inventory_balances row when balance is uninitialized.
		LockedBalance bal = lockBalance(cmd.tenantId(), cmd.productId())
				.orElseThrow(() -> InventoryException.conflict(
						"BALANCE_NOT_INITIALIZED",
						"Sản phẩm chưa được khởi tạo số dư tồn kho, không thể mở phiên kiểm kê."));

		// D8-02: Read clock AFTER acquiring inventory_balances FOR UPDATE lock so expiry checks match post-lock reality.
		Instant now = clock.instant();
		Timestamp nowTs = Timestamp.from(now);
		jdbc.sql("""
				UPDATE stock_count_sessions
				SET status = 'EXPIRED',
				    closed_at = expires_at,
				    updated_at = :now
				WHERE tenant_id = :tenantId
				  AND status = 'OPEN'
				  AND expires_at <= :now
				  AND (product_id = :productId OR counted_by = :actorId)
				""")
				.param("now", nowTs)
				.param("tenantId", cmd.tenantId())
				.param("productId", cmd.productId())
				.param("actorId", cmd.actorUserId())
				.update();

		Boolean hasActiveReservation = jdbc.sql("""
				SELECT EXISTS (
				    SELECT 1
				    FROM stock_reservations r
				    JOIN stock_reservation_items i
				      ON i.tenant_id = r.tenant_id AND i.reservation_id = r.reservation_id
				    WHERE r.tenant_id = :tenantId
				      AND i.product_id = :productId
				      AND r.status = 'ACTIVE'
				)
				""")
				.param("tenantId", cmd.tenantId())
				.param("productId", cmd.productId())
				.query(Boolean.class)
				.single();
		if (Boolean.TRUE.equals(hasActiveReservation)) {
			throw InventoryException.conflict(
					"PRODUCT_HAS_ACTIVE_RESERVATION",
					"Sản phẩm đang có giữ hàng hoạt động (bao gồm đơn chờ đối soát), không thể kiểm kê.");
		}

		Boolean hasPendingAdjustment = jdbc.sql("""
				SELECT EXISTS (
				    SELECT 1 FROM stock_adjustment_requests
				    WHERE tenant_id = :tenantId AND product_id = :productId AND status = 'PENDING'
				)
				""")
				.param("tenantId", cmd.tenantId())
				.param("productId", cmd.productId())
				.query(Boolean.class)
				.single();
		if (Boolean.TRUE.equals(hasPendingAdjustment)) {
			throw InventoryException.conflict(
					"PRODUCT_HAS_PENDING_ADJUSTMENT",
					"Sản phẩm đang có yêu cầu điều chỉnh chờ duyệt, không thể mở phiên kiểm kê mới.");
		}

		UUID recountOfCountId = null;
		if (cmd.recountOfAdjustmentId() != null) {
			RecountTarget target = jdbc.sql("""
					SELECT count_id, status, requested_by
					FROM stock_adjustment_requests
					WHERE tenant_id = :tenantId AND product_id = :productId AND adjustment_id = :adjId
					FOR UPDATE
					""")
					.param("tenantId", cmd.tenantId())
					.param("productId", cmd.productId())
					.param("adjId", cmd.recountOfAdjustmentId())
					.query((rs, rowNum) -> new RecountTarget(
							rs.getObject("count_id", UUID.class),
							AdjustmentStatus.valueOf(rs.getString("status")),
							rs.getObject("requested_by", UUID.class)))
					.optional()
					.orElseThrow(() -> InventoryException.notFound(
							"ADJUSTMENT_NOT_FOUND", "Không tìm thấy yêu cầu điều chỉnh để kiểm kê lại."));
			// D9-01: Verify recount ownership BEFORE disclosing adjustment status (SC04, SC13, SC17).
			if (!target.requestedBy().equals(cmd.actorUserId())) {
				throw InventoryException.forbidden(
						"FORBIDDEN",
						"Chỉ người đã gửi yêu cầu điều chỉnh mới được mở phiên kiểm kê lại cho yêu cầu này.");
			}
			if (target.status() == AdjustmentStatus.APPROVED) {
				throw InventoryException.conflict(
						"RECOUNT_NOT_ALLOWED_FOR_APPROVED",
						"Yêu cầu điều chỉnh đã được duyệt không được kiểm kê lại theo liên kết cũ.");
			}
			if (target.status() != AdjustmentStatus.REJECTED && target.status() != AdjustmentStatus.WITHDRAWN) {
				throw InventoryException.conflict(
						"RECOUNT_NOT_ALLOWED_FOR_STATUS",
						"Chỉ được kiểm kê lại từ yêu cầu điều chỉnh ở trạng thái REJECTED hoặc WITHDRAWN.");
			}
			recountOfCountId = target.countId();
		}

		Optional<SessionRow> existingOnProduct = findOpenSessionByProduct(cmd.tenantId(), cmd.productId(), nowTs);
		if (existingOnProduct.isPresent()) {
			SessionRow row = existingOnProduct.get();
			if (row.countedBy().equals(cmd.actorUserId())
					&& Objects.equals(row.recountOfAdjustmentId(), cmd.recountOfAdjustmentId())
					&& Objects.equals(row.sourceIncidentId(), cmd.sourceIncidentId())) {
				CountSessionView resumed = toView(row, true);
				operations.markSucceeded(cmd.tenantId(), claim.operationId(), serializeSessionResult(resumed));
				return resumed;
			}
			throw InventoryException.conflict(
					"PRODUCT_ALREADY_BEING_COUNTED",
					"Sản phẩm đang được kiểm kê trong một phiên đang mở.");
		}

		Optional<UUID> actorOpenSessionId = findOpenSessionIdByActor(cmd.tenantId(), cmd.actorUserId(), nowTs);
		if (actorOpenSessionId.isPresent()) {
			throw new InventoryException(
					org.springframework.http.HttpStatus.CONFLICT,
					"USER_ALREADY_HAS_OPEN_SESSION",
					com.ragpos.inventory_service.domain.model.RejectionClass.DEFINITIVE_BUSINESS_REJECTION,
					"Bạn đang có một phiên kiểm kê khác chưa kết thúc.",
					Map.of("activeSessionId", actorOpenSessionId.get().toString()),
					null,
					null);
		}

		Instant openedAt = now;
		Instant expiresAt = StockCountPolicy.initialExpiresAt(openedAt);
		SessionRow inserted;
		try {
			inserted = jdbc.sql("""
					INSERT INTO stock_count_sessions (
					    tenant_id, product_id, counted_by, status,
					    cutoff_on_hand, cutoff_version, opened_at, expires_at,
					    extension_count, recount_of_count_id, recount_of_adjustment_id, source_incident_id,
					    created_at, updated_at
					)
					VALUES (
					    :tenantId, :productId, :countedBy, 'OPEN',
					    :cutoffOnHand, :cutoffVersion, :openedAt, :expiresAt,
					    0, :recountCountId, :recountAdjId, :sourceIncidentId,
					    :now, :now
					)
					RETURNING session_id, tenant_id, product_id, counted_by, status,
					          opened_at, expires_at, extension_count, closed_at,
					          recount_of_count_id, recount_of_adjustment_id, source_incident_id
					""")
					.param("tenantId", cmd.tenantId())
					.param("productId", cmd.productId())
					.param("countedBy", cmd.actorUserId())
					.param("cutoffOnHand", bal.onHand())
					.param("cutoffVersion", bal.version())
					.param("openedAt", Timestamp.from(openedAt))
					.param("expiresAt", Timestamp.from(expiresAt))
					.param("recountCountId", recountOfCountId)
					.param("recountAdjId", cmd.recountOfAdjustmentId())
					.param("sourceIncidentId", cmd.sourceIncidentId())
					.param("now", nowTs)
					.query(JdbcStockCountStore::mapSessionRow)
					.single();
		} catch (DataIntegrityViolationException ex) {
			throw classifyOpenUniqueViolation(ex);
		}

		CountSessionView created = toView(inserted, false);
		operations.markSucceeded(cmd.tenantId(), claim.operationId(), serializeSessionResult(created));
		return created;
	}

	@Override
	@Transactional
	public ExtendOutcome extendSession(
			UUID tenantId,
			UUID actorUserId,
			UUID sessionId,
			String requestKey,
			String requestHash,
			Instant fallbackNow) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				tenantId, InventoryOperationType.EXTEND_COUNT_SESSION, requestKey, requestHash,
				actorUserId, SOURCE_SERVICE, sessionId);
		if (!claim.claimed()) {
			return new ExtendOutcome.Extended(readStored(claim.existingResultJson()));
		}

		// D8-02: Enforce universal lock order (inventory_balances -> stock_count_sessions) and evaluate now AFTER locks!
		UUID productId = findSessionProductId(tenantId, sessionId)
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		lockBalance(tenantId, productId);
		SessionRow row = lockSession(tenantId, sessionId)
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		Instant now = clock.instant();

		if (!row.countedBy().equals(actorUserId)) {
			throw InventoryException.forbidden(
					"FORBIDDEN", "Chỉ người đang thực hiện phiên kiểm kê mới được gia hạn.");
		}
		if (row.status() == CountSessionStatus.COMPLETED || row.status() == CountSessionStatus.CANCELLED) {
			throw InventoryException.conflict(
					"SESSION_ALREADY_CLOSED", "Phiên kiểm kê đã kết thúc (" + row.status() + ").");
		}

		if (row.status() == CountSessionStatus.EXPIRED || StockCountPolicy.isExpiredAt(row.expiresAt(), now)) {
			SessionRow expiredRow = row;
			if (row.status() == CountSessionStatus.OPEN) {
				expiredRow = markSessionExpiredLocked(tenantId, sessionId, row.expiresAt(), now);
			}
			markOperationExpired(tenantId, claim.operationId(), sessionId, "Phiên kiểm kê đã hết hạn, không thể gia hạn.");
			return new ExtendOutcome.Expired(toView(expiredRow, false));
		}

		Instant newExpiresAt = StockCountPolicy.nextExpiresAt(
				row.openedAt(), row.expiresAt(), row.extensionCount(), now);

		SessionRow updated = jdbc.sql("""
				UPDATE stock_count_sessions
				SET expires_at = :newExpiresAt,
				    extension_count = extension_count + 1,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND session_id = :sessionId AND status = 'OPEN'
				RETURNING session_id, tenant_id, product_id, counted_by, status,
				          opened_at, expires_at, extension_count, closed_at,
				          recount_of_count_id, recount_of_adjustment_id, source_incident_id
				""")
				.param("newExpiresAt", Timestamp.from(newExpiresAt))
				.param("now", Timestamp.from(now))
				.param("tenantId", tenantId)
				.param("sessionId", sessionId)
				.query(JdbcStockCountStore::mapSessionRow)
				.single();

		CountSessionView view = toView(updated, false);
		operations.markSucceeded(tenantId, claim.operationId(), serializeSessionResult(view));
		return new ExtendOutcome.Extended(view);
	}

	@Override
	@Transactional
	public CancelOutcome cancelSession(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			UUID sessionId,
			String reason,
			String requestKey,
			String requestHash,
			Instant fallbackNow) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				tenantId, InventoryOperationType.CANCEL_COUNT_SESSION, requestKey, requestHash,
				actorUserId, SOURCE_SERVICE, sessionId);
		if (!claim.claimed()) {
			return new CancelOutcome.Cancelled(readStored(claim.existingResultJson()));
		}

		// D8-02: Enforce universal lock order (inventory_balances -> stock_count_sessions) and evaluate now AFTER locks!
		UUID productId = findSessionProductId(tenantId, sessionId)
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		lockBalance(tenantId, productId);
		SessionRow row = lockSession(tenantId, sessionId)
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		Instant now = clock.instant();

		boolean isSelf = row.countedBy().equals(actorUserId);
		if (!isOwner && !isSelf) {
			throw InventoryException.forbidden(
					"FORBIDDEN", "Chỉ người mở phiên hoặc Chủ hộ mới được hủy phiên kiểm kê.");
		}
		String validatedReason = StockCountPolicy.validateCancelReason(isOwner, isSelf, reason);

		if (row.status() == CountSessionStatus.COMPLETED || row.status() == CountSessionStatus.CANCELLED) {
			throw InventoryException.conflict(
					"SESSION_ALREADY_CLOSED", "Phiên kiểm kê đã ở trạng thái cuối (" + row.status() + ").");
		}

		if (row.status() == CountSessionStatus.EXPIRED || StockCountPolicy.isExpiredAt(row.expiresAt(), now)) {
			SessionRow expiredRow = row;
			if (row.status() == CountSessionStatus.OPEN) {
				expiredRow = markSessionExpiredLocked(tenantId, sessionId, row.expiresAt(), now);
			}
			markOperationExpired(tenantId, claim.operationId(), sessionId, "Phiên kiểm kê đã hết hạn trước khi hủy.");
			return new CancelOutcome.Expired(toView(expiredRow, false));
		}

		SessionRow cancelled = jdbc.sql("""
				UPDATE stock_count_sessions
				SET status = 'CANCELLED',
				    closed_at = :now,
				    cancelled_by = :actorId,
				    cancel_reason = :reason,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND session_id = :sessionId AND status = 'OPEN'
				RETURNING session_id, tenant_id, product_id, counted_by, status,
				          opened_at, expires_at, extension_count, closed_at,
				          recount_of_count_id, recount_of_adjustment_id, source_incident_id
				""")
				.param("now", Timestamp.from(now))
				.param("actorId", actorUserId)
				.param("reason", validatedReason)
				.param("tenantId", tenantId)
				.param("sessionId", sessionId)
				.query(JdbcStockCountStore::mapSessionRow)
				.single();

		CountSessionView view = toView(cancelled, false);
		operations.markSucceeded(tenantId, claim.operationId(), serializeSessionResult(view));
		return new CancelOutcome.Cancelled(view);
	}

	@Override
	@Transactional
	public Optional<CountSessionView> findActiveSessionForActor(UUID tenantId, UUID actorUserId) {
		Instant now = clock.instant();
		Timestamp nowTs = Timestamp.from(now);
		jdbc.sql("""
				UPDATE stock_count_sessions
				SET status = 'EXPIRED',
				    closed_at = expires_at,
				    updated_at = :now
				WHERE tenant_id = :tenantId
				  AND counted_by = :actorId
				  AND status = 'OPEN'
				  AND expires_at <= :now
				""")
				.param("tenantId", tenantId)
				.param("actorId", actorUserId)
				.param("now", nowTs)
				.update();

		return jdbc.sql("""
				SELECT session_id, tenant_id, product_id, counted_by, status,
				       opened_at, expires_at, extension_count, closed_at,
				       recount_of_count_id, recount_of_adjustment_id, source_incident_id
				FROM stock_count_sessions
				WHERE tenant_id = :tenantId
				  AND counted_by = :actorId
				  AND status = 'OPEN'
				  AND expires_at > :now
				LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("actorId", actorUserId)
				.param("now", nowTs)
				.query(JdbcStockCountStore::mapSessionRow)
				.optional()
				.map(r -> toView(r, true));
	}

	@Override
	public Optional<SessionProductMeta> findSessionProductMeta(UUID tenantId, UUID sessionId) {
		return jdbc.sql("""
				SELECT s.session_id, s.product_id, s.counted_by,
				       b.unit_code, b.quantity_scale, s.cutoff_on_hand, s.status
				FROM stock_count_sessions s
				JOIN inventory_balances b
				  ON b.tenant_id = s.tenant_id AND b.product_id = s.product_id
				WHERE s.tenant_id = :tenantId AND s.session_id = :sessionId
				""")
				.param("tenantId", tenantId)
				.param("sessionId", sessionId)
				.query((rs, rowNum) -> new SessionProductMeta(
						rs.getObject("session_id", UUID.class),
						rs.getObject("product_id", UUID.class),
						rs.getObject("counted_by", UUID.class),
						rs.getString("unit_code"),
						rs.getInt("quantity_scale"),
						rs.getBigDecimal("cutoff_on_hand"),
						rs.getString("status")))
				.optional();
	}

	@Override
	@Transactional
	public PreviewOutcome previewCount(
			UUID tenantId,
			UUID actorUserId,
			UUID sessionId,
			BigDecimal normalizedActualQuantity) {
		UUID productId = findSessionProductId(tenantId, sessionId)
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		lockBalance(tenantId, productId);
		SessionDetailRow row = lockSessionDetail(tenantId, sessionId)
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		Instant now = clock.instant();

		if (!row.countedBy().equals(actorUserId)) {
			throw InventoryException.forbidden("FORBIDDEN", "Chỉ người mở phiên mới được xem đối chiếu kiểm kê.");
		}
		if (row.status() == CountSessionStatus.COMPLETED || row.status() == CountSessionStatus.CANCELLED) {
			throw InventoryException.conflict(
					"SESSION_ALREADY_CLOSED", "Phiên kiểm kê đã kết thúc (" + row.status() + ").");
		}
		if (row.status() == CountSessionStatus.EXPIRED || StockCountPolicy.isExpiredAt(row.expiresAt(), now)) {
			SessionRow expiredRow = row.status() == CountSessionStatus.OPEN
					? markSessionExpiredLocked(tenantId, sessionId, row.expiresAt(), now)
					: row.toSessionRow();
			return new PreviewOutcome.Expired(toView(expiredRow, false));
		}

		BigDecimal delta = normalizedActualQuantity.subtract(row.cutoffOnHand());
		return new PreviewOutcome.Ready(new CountPreviewResult(
				row.cutoffOnHand(),
				normalizedActualQuantity,
				delta,
				delta.compareTo(BigDecimal.ZERO) != 0));
	}

	@Override
	@Transactional
	public SubmitOutcome submitCount(SubmitPersistenceCommand cmd) {
		OperationRequestSupport.ClaimResult claim = operations.claimOrReplayUser(
				cmd.tenantId(), InventoryOperationType.SUBMIT_COUNT, cmd.requestKey(), cmd.requestHash(),
				cmd.actorUserId(), SOURCE_SERVICE, cmd.sessionId());
		if (!claim.claimed()) {
			return new SubmitOutcome.Submitted(readStoredSubmission(claim.existingResultJson()));
		}

		UUID productId = findSessionProductId(cmd.tenantId(), cmd.sessionId())
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		lockBalance(cmd.tenantId(), productId);
		SessionDetailRow row = lockSessionDetail(cmd.tenantId(), cmd.sessionId())
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		Instant now = clock.instant();

		if (!row.countedBy().equals(cmd.actorUserId())) {
			throw InventoryException.forbidden("FORBIDDEN", "Chỉ người mở phiên mới được gửi kết quả kiểm kê.");
		}
		if (row.status() == CountSessionStatus.COMPLETED || row.status() == CountSessionStatus.CANCELLED) {
			throw InventoryException.conflict(
					"SESSION_ALREADY_CLOSED", "Phiên kiểm kê đã kết thúc (" + row.status() + ").");
		}
		if (row.status() == CountSessionStatus.EXPIRED || StockCountPolicy.isExpiredAt(row.expiresAt(), now)) {
			SessionRow expiredRow = row.status() == CountSessionStatus.OPEN
					? markSessionExpiredLocked(cmd.tenantId(), cmd.sessionId(), row.expiresAt(), now)
					: row.toSessionRow();
			markOperationExpired(cmd.tenantId(), claim.operationId(), cmd.sessionId(), "Phiên kiểm kê đã hết hạn trước khi gửi kết quả.");
			return new SubmitOutcome.Expired(toView(expiredRow, false));
		}

		BigDecimal delta = cmd.actualQuantity().subtract(row.cutoffOnHand());
		StockCountPolicy.validateDiscrepancyReason(delta, cmd.reasonCode(), cmd.note());

		Timestamp nowTs = Timestamp.from(now);
		InsertedCount insertedCount = jdbc.sql("""
				INSERT INTO stock_counts (
				    tenant_id, product_id, count_session_id, counted_at, cutoff_version,
				    system_quantity, actual_quantity, counted_by, note,
				    reason_code, recount_of_count_id, recount_of_adjustment_id, source_incident_id, created_at
				)
				VALUES (
				    :tenantId, :productId, :sessionId, :countedAt, :cutoffVersion,
				    :systemQty, :actualQty, :countedBy, :note,
				    :reasonCode, :recountCountId, :recountAdjId, :sourceIncidentId, :countedAt
				)
				RETURNING count_id, delta_quantity, counted_at
				""")
				.param("tenantId", cmd.tenantId())
				.param("productId", row.productId())
				.param("sessionId", row.sessionId())
				.param("countedAt", nowTs)
				.param("cutoffVersion", row.cutoffVersion())
				.param("systemQty", row.cutoffOnHand())
				.param("actualQty", cmd.actualQuantity())
				.param("countedBy", cmd.actorUserId())
				.param("note", cmd.note())
				.param("reasonCode", cmd.reasonCode() == null ? null : cmd.reasonCode().name())
				.param("recountCountId", row.recountOfCountId())
				.param("recountAdjId", row.recountOfAdjustmentId())
				.param("sourceIncidentId", row.sourceIncidentId())
				.query((rs, rowNum) -> new InsertedCount(
						rs.getObject("count_id", UUID.class),
						rs.getBigDecimal("delta_quantity"),
						rs.getTimestamp("counted_at").toInstant()))
				.single();

		jdbc.sql("""
				UPDATE stock_count_sessions
				SET status = 'COMPLETED',
				    closed_at = :now,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND session_id = :sessionId AND status = 'OPEN'
				""")
				.param("now", nowTs)
				.param("tenantId", cmd.tenantId())
				.param("sessionId", row.sessionId())
				.update();

		UUID adjustmentId = null;
		String adjustmentStatus = null;
		if (insertedCount.deltaQuantity().compareTo(BigDecimal.ZERO) != 0 && cmd.createAdjustmentIfMismatch()) {
			String adjReason = buildAdjustmentReason(cmd.reasonCode(), cmd.note());
			adjustmentId = jdbc.sql("""
					INSERT INTO stock_adjustment_requests (
					    tenant_id, product_id, count_id, status, reason,
					    requested_by, supersedes_id, created_at
					)
					VALUES (
					    :tenantId, :productId, :countId, 'PENDING', :reason,
					    :requestedBy, :supersedesId, :now
					)
					RETURNING adjustment_id
					""")
					.param("tenantId", cmd.tenantId())
					.param("productId", row.productId())
					.param("countId", insertedCount.countId())
					.param("reason", adjReason)
					.param("requestedBy", cmd.actorUserId())
					.param("supersedesId", row.recountOfAdjustmentId())
					.param("now", nowTs)
					.query(UUID.class)
					.single();
			adjustmentStatus = AdjustmentStatus.PENDING.name();
		}

		if (row.sourceIncidentId() != null) {
			// D9-03: Attach atomically inside the same TX when ReturnIncidentLinkPort uses local DB (Plan 07),
			// failing closed and rolling back count/session/operation if unverified or conflicting.
			returnIncidents.attachCompletedCount(cmd.tenantId(), row.sourceIncidentId(), insertedCount.countId());
		}

		CountSubmissionResult freshResult = new CountSubmissionResult(
				insertedCount.countId(),
				row.sessionId(),
				row.productId(),
				CountSessionStatus.COMPLETED.name(),
				row.cutoffOnHand(),
				cmd.actualQuantity(),
				insertedCount.deltaQuantity(),
				cmd.reasonCode() == null ? null : cmd.reasonCode().name(),
				cmd.note(),
				adjustmentId,
				adjustmentStatus,
				cmd.approvalBlockedReason(),
				row.recountOfCountId(),
				row.recountOfAdjustmentId(),
				row.sourceIncidentId(),
				insertedCount.countedAt(),
				true);

		operations.markSucceeded(cmd.tenantId(), claim.operationId(), serializeSubmissionResult(freshResult));
		return new SubmitOutcome.Submitted(freshResult);
	}

	private Optional<SessionRow> findOpenSessionByProduct(UUID tenantId, UUID productId, Timestamp nowTs) {
		return jdbc.sql("""
				SELECT session_id, tenant_id, product_id, counted_by, status,
				       opened_at, expires_at, extension_count, closed_at,
				       recount_of_count_id, recount_of_adjustment_id, source_incident_id
				FROM stock_count_sessions
				WHERE tenant_id = :tenantId AND product_id = :productId AND status = 'OPEN' AND expires_at > :now
				LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("now", nowTs)
				.query(JdbcStockCountStore::mapSessionRow)
				.optional();
	}

	private Optional<UUID> findOpenSessionIdByActor(UUID tenantId, UUID actorUserId, Timestamp nowTs) {
		return jdbc.sql("""
				SELECT session_id
				FROM stock_count_sessions
				WHERE tenant_id = :tenantId AND counted_by = :actorId AND status = 'OPEN' AND expires_at > :now
				LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("actorId", actorUserId)
				.param("now", nowTs)
				.query(UUID.class)
				.optional();
	}

	private Optional<UUID> findSessionProductId(UUID tenantId, UUID sessionId) {
		return jdbc.sql("""
				SELECT product_id
				FROM stock_count_sessions
				WHERE tenant_id = :tenantId AND session_id = :sessionId
				""")
				.param("tenantId", tenantId)
				.param("sessionId", sessionId)
				.query(UUID.class)
				.optional();
	}

	private Optional<LockedBalance> lockBalance(UUID tenantId, UUID productId) {
		return jdbc.sql("""
				SELECT on_hand_quantity, version
				FROM inventory_balances
				WHERE tenant_id = :tenantId AND product_id = :productId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query((rs, rowNum) -> new LockedBalance(
						rs.getBigDecimal("on_hand_quantity"),
						rs.getLong("version")))
				.optional();
	}

	private Optional<SessionDetailRow> lockSessionDetail(UUID tenantId, UUID sessionId) {
		return jdbc.sql("""
				SELECT session_id, tenant_id, product_id, counted_by, status,
				       cutoff_on_hand, cutoff_version, opened_at, expires_at, extension_count, closed_at,
				       recount_of_count_id, recount_of_adjustment_id, source_incident_id
				FROM stock_count_sessions
				WHERE tenant_id = :tenantId AND session_id = :sessionId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("sessionId", sessionId)
				.query((rs, rowNum) -> {
					Timestamp closedTs = rs.getTimestamp("closed_at");
					return new SessionDetailRow(
							rs.getObject("session_id", UUID.class),
							rs.getObject("tenant_id", UUID.class),
							rs.getObject("product_id", UUID.class),
							rs.getObject("counted_by", UUID.class),
							CountSessionStatus.valueOf(rs.getString("status")),
							rs.getBigDecimal("cutoff_on_hand"),
							rs.getLong("cutoff_version"),
							rs.getTimestamp("opened_at").toInstant(),
							rs.getTimestamp("expires_at").toInstant(),
							rs.getInt("extension_count"),
							closedTs == null ? null : closedTs.toInstant(),
							rs.getObject("recount_of_count_id", UUID.class),
							rs.getObject("recount_of_adjustment_id", UUID.class),
							rs.getObject("source_incident_id", UUID.class));
				})
				.optional();
	}

	private static String buildAdjustmentReason(DiscrepancyReason reasonCode, String note) {
		String code = reasonCode == null ? DiscrepancyReason.UNKNOWN.name() : reasonCode.name();
		if (note == null || note.isBlank()) {
			return code;
		}
		return code + ": " + note;
	}

	private String serializeSubmissionResult(CountSubmissionResult res) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("resourceId", res.countId());
		map.put("countId", res.countId());
		map.put("sessionId", res.sessionId());
		map.put("productId", res.productId());
		map.put("sessionStatus", res.sessionStatus());
		map.put("systemQuantity", res.systemQuantity());
		map.put("actualQuantity", res.actualQuantity());
		map.put("deltaQuantity", res.deltaQuantity());
		map.put("reasonCode", res.reasonCode());
		map.put("note", res.note());
		map.put("adjustmentId", res.adjustmentId());
		map.put("adjustmentStatus", res.adjustmentStatus());
		map.put("approvalBlockedReason", res.approvalBlockedReason());
		map.put("recountOfCountId", res.recountOfCountId());
		map.put("recountOfAdjustmentId", res.recountOfAdjustmentId());
		map.put("sourceIncidentId", res.sourceIncidentId());
		map.put("countedAt", res.countedAt());
		return objectMapper.writeValueAsString(map);
	}

	private CountSubmissionResult readStoredSubmission(String json) {
		if (json == null || json.isBlank()) {
			throw InventoryException.serviceUnavailable(
					"OPERATION_RESULT_MISSING", "Không đọc được kết quả kiểm kê đã lưu.");
		}
		StoredSubmissionView s = objectMapper.readValue(json, StoredSubmissionView.class);
		return new CountSubmissionResult(
				s.countId(),
				s.sessionId(),
				s.productId(),
				s.sessionStatus(),
				s.systemQuantity(),
				s.actualQuantity(),
				s.deltaQuantity(),
				s.reasonCode(),
				s.note(),
				s.adjustmentId(),
				s.adjustmentStatus(),
				s.approvalBlockedReason(),
				s.recountOfCountId(),
				s.recountOfAdjustmentId(),
				s.sourceIncidentId(),
				s.countedAt(),
				false);
	}

	private Optional<SessionRow> lockSession(UUID tenantId, UUID sessionId) {
		return jdbc.sql("""
				SELECT session_id, tenant_id, product_id, counted_by, status,
				       opened_at, expires_at, extension_count, closed_at,
				       recount_of_count_id, recount_of_adjustment_id, source_incident_id
				FROM stock_count_sessions
				WHERE tenant_id = :tenantId AND session_id = :sessionId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("sessionId", sessionId)
				.query(JdbcStockCountStore::mapSessionRow)
				.optional();
	}

	private SessionRow markSessionExpiredLocked(UUID tenantId, UUID sessionId, Instant expiresAt, Instant now) {
		return jdbc.sql("""
				UPDATE stock_count_sessions
				SET status = 'EXPIRED',
				    closed_at = :expiresAt,
				    updated_at = :now
				WHERE tenant_id = :tenantId AND session_id = :sessionId AND status = 'OPEN'
				RETURNING session_id, tenant_id, product_id, counted_by, status,
				          opened_at, expires_at, extension_count, closed_at,
				          recount_of_count_id, recount_of_adjustment_id, source_incident_id
				""")
				.param("expiresAt", Timestamp.from(expiresAt))
				.param("now", Timestamp.from(now))
				.param("tenantId", tenantId)
				.param("sessionId", sessionId)
				.query(JdbcStockCountStore::mapSessionRow)
				.single();
	}

	private void markOperationExpired(UUID tenantId, UUID operationId, UUID sessionId, String msg) {
		Map<String, Object> errPayload = new LinkedHashMap<>();
		errPayload.put("resourceId", sessionId);
		errPayload.put("sessionId", sessionId);
		errPayload.put("errorCode", "SESSION_EXPIRED");
		errPayload.put("rejectionClass", "DEFINITIVE_BUSINESS_REJECTION");
		operations.markFailedWithResult(tenantId, operationId, objectMapper.writeValueAsString(errPayload), msg);
	}

	private static InventoryException classifyOpenUniqueViolation(DataIntegrityViolationException ex) {
		String msg = ex.getMessage() == null ? "" : ex.getMessage();
		if (msg.contains("stock_count_sessions_open_user_uq")) {
			return InventoryException.conflict(
					"USER_ALREADY_HAS_OPEN_SESSION",
					"Bạn đang có một phiên kiểm kê khác chưa kết thúc.");
		}
		if (msg.contains("stock_count_sessions_open_product_uq")) {
			return InventoryException.conflict(
					"PRODUCT_ALREADY_BEING_COUNTED",
					"Sản phẩm đang được kiểm kê trong một phiên đang mở.");
		}
		throw ex;
	}

	private String serializeSessionResult(CountSessionView view) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("resourceId", view.sessionId());
		map.put("sessionId", view.sessionId());
		map.put("productId", view.productId());
		map.put("status", view.status());
		map.put("openedAt", view.openedAt());
		map.put("expiresAt", view.expiresAt());
		map.put("extensionCount", view.extensionCount());
		map.put("maxExtensions", view.maxExtensions());
		map.put("recountOfAdjustmentId", view.recountOfAdjustmentId());
		map.put("recountOfCountId", view.recountOfCountId());
		map.put("sourceIncidentId", view.sourceIncidentId());
		map.put("resumedExisting", view.resumedExisting());
		return objectMapper.writeValueAsString(map);
	}

	private CountSessionView readStored(String json) {
		if (json == null || json.isBlank()) {
			throw InventoryException.serviceUnavailable(
					"OPERATION_RESULT_MISSING", "Không đọc được kết quả phiên kiểm kê đã lưu.");
		}
		StoredSessionView stored = objectMapper.readValue(json, StoredSessionView.class);
		return new CountSessionView(
				stored.sessionId(),
				stored.productId(),
				stored.status(),
				stored.openedAt(),
				stored.expiresAt(),
				stored.extensionCount(),
				stored.maxExtensions(),
				stored.recountOfAdjustmentId(),
				stored.recountOfCountId(),
				stored.sourceIncidentId(),
				Boolean.TRUE.equals(stored.resumedExisting()));
	}

	private static CountSessionView toView(SessionRow r, boolean resumedExisting) {
		return new CountSessionView(
				r.sessionId(),
				r.productId(),
				r.status().name(),
				r.openedAt(),
				r.expiresAt(),
				r.extensionCount(),
				StockCountPolicy.MAX_EXTENSIONS,
				r.recountOfAdjustmentId(),
				r.recountOfCountId(),
				r.sourceIncidentId(),
				resumedExisting);
	}

	private static SessionRow mapSessionRow(ResultSet rs, int rowNum) throws SQLException {
		Timestamp closedTs = rs.getTimestamp("closed_at");
		return new SessionRow(
				rs.getObject("session_id", UUID.class),
				rs.getObject("tenant_id", UUID.class),
				rs.getObject("product_id", UUID.class),
				rs.getObject("counted_by", UUID.class),
				CountSessionStatus.valueOf(rs.getString("status")),
				rs.getTimestamp("opened_at").toInstant(),
				rs.getTimestamp("expires_at").toInstant(),
				rs.getInt("extension_count"),
				closedTs == null ? null : closedTs.toInstant(),
				rs.getObject("recount_of_count_id", UUID.class),
				rs.getObject("recount_of_adjustment_id", UUID.class),
				rs.getObject("source_incident_id", UUID.class));
	}

	private record LockedBalance(BigDecimal onHand, long version) {
	}

	private record RecountTarget(UUID countId, AdjustmentStatus status, UUID requestedBy) {
	}

	private record SessionRow(
			UUID sessionId,
			UUID tenantId,
			UUID productId,
			UUID countedBy,
			CountSessionStatus status,
			Instant openedAt,
			Instant expiresAt,
			int extensionCount,
			Instant closedAt,
			UUID recountOfCountId,
			UUID recountOfAdjustmentId,
			UUID sourceIncidentId) {
	}

	private record InsertedCount(UUID countId, BigDecimal deltaQuantity, Instant countedAt) {
	}

	private record SessionDetailRow(
			UUID sessionId,
			UUID tenantId,
			UUID productId,
			UUID countedBy,
			CountSessionStatus status,
			BigDecimal cutoffOnHand,
			long cutoffVersion,
			Instant openedAt,
			Instant expiresAt,
			int extensionCount,
			Instant closedAt,
			UUID recountOfCountId,
			UUID recountOfAdjustmentId,
			UUID sourceIncidentId) {

		SessionRow toSessionRow() {
			return new SessionRow(
					sessionId, tenantId, productId, countedBy, status,
					openedAt, expiresAt, extensionCount, closedAt,
					recountOfCountId, recountOfAdjustmentId, sourceIncidentId);
		}
	}

	@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
	private record StoredSubmissionView(
			UUID countId,
			UUID sessionId,
			UUID productId,
			String sessionStatus,
			BigDecimal systemQuantity,
			BigDecimal actualQuantity,
			BigDecimal deltaQuantity,
			String reasonCode,
			String note,
			UUID adjustmentId,
			String adjustmentStatus,
			String approvalBlockedReason,
			UUID recountOfCountId,
			UUID recountOfAdjustmentId,
			UUID sourceIncidentId,
			Instant countedAt) {
	}

	@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
	private record StoredSessionView(
			UUID sessionId,
			UUID productId,
			String status,
			Instant openedAt,
			Instant expiresAt,
			int extensionCount,
			int maxExtensions,
			UUID recountOfAdjustmentId,
			UUID recountOfCountId,
			UUID sourceIncidentId,
			Boolean resumedExisting) {
	}
}
