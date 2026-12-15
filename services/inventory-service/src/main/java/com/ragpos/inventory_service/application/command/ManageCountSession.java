package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.port.out.StockCountStore;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CancelOutcome;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSessionView;
import com.ragpos.inventory_service.application.port.out.StockCountStore.ExtendOutcome;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Manages extension (F14), cancellation (SC03), and expiry (F13) of stock count sessions.
 * EXPIRED commits inside store transaction before throwing 409 outside so rollback never undoes expiry.
 */
@Service
public class ManageCountSession {

	private static final String PERMISSION_COUNT = "inventory.count";

	private final StockCountStore store;
	private final Clock clock;

	@org.springframework.beans.factory.annotation.Autowired
	public ManageCountSession(
			StockCountStore store,
			org.springframework.beans.factory.ObjectProvider<Clock> clockProvider) {
		this(store, clockProvider.getIfAvailable(Clock::systemUTC));
	}

	public ManageCountSession(StockCountStore store, Clock clock) {
		this.store = store;
		this.clock = clock;
	}

	public CountSessionView extend(
			UUID tenantId,
			UUID actorUserId,
			Set<String> permissions,
			UUID sessionId,
			String rawRequestKey) {
		if (tenantId == null || actorUserId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người dùng hoặc hộ kinh doanh.");
		}
		if (permissions == null || !permissions.contains(PERMISSION_COUNT)) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền gia hạn phiên kiểm kê.");
		}
		if (sessionId == null) {
			throw InventoryException.badRequest("SESSION_REQUIRED", "Mã phiên kiểm kê là bắt buộc.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);
		Map<String, Object> payload = Map.of("sessionId", sessionId);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.EXTEND_COUNT_SESSION, sessionId, "extend_count_session", payload);

		ExtendOutcome outcome = store.extendSession(
				tenantId, actorUserId, sessionId, requestKey, requestHash, clock.instant());
		if (outcome instanceof ExtendOutcome.Expired) {
			throw InventoryException.conflict(
					"SESSION_EXPIRED", "Phiên kiểm kê đã hết hạn, không thể gia hạn.");
		}
		return ((ExtendOutcome.Extended) outcome).session();
	}

	public CountSessionView cancel(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions,
			UUID sessionId,
			String rawReason,
			String rawRequestKey) {
		if (tenantId == null || actorUserId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người dùng hoặc hộ kinh doanh.");
		}
		boolean canCount = permissions != null && permissions.contains(PERMISSION_COUNT);
		if (!isOwner && !canCount) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền hủy phiên kiểm kê.");
		}
		if (sessionId == null) {
			throw InventoryException.badRequest("SESSION_REQUIRED", "Mã phiên kiểm kê là bắt buộc.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);
		String normalizedReason = InventoryRules.normalizeOptionalBounded(
				rawReason, 500, "reason", "Lý do hủy phiên kiểm kê");

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("sessionId", sessionId);
		payload.put("reason", normalizedReason);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.CANCEL_COUNT_SESSION, sessionId, "cancel_count_session", payload);

		CancelOutcome outcome = store.cancelSession(
				tenantId, actorUserId, isOwner, sessionId, normalizedReason, requestKey, requestHash, clock.instant());
		if (outcome instanceof CancelOutcome.Expired) {
			throw InventoryException.conflict(
					"SESSION_EXPIRED", "Phiên kiểm kê đã hết hạn trước khi hủy.");
		}
		return ((CancelOutcome.Cancelled) outcome).session();
	}

	public int expireOverdueSessions(int batchSize) {
		return store.expireOverdueSessions(clock.instant(), Math.max(1, Math.min(batchSize, 500)));
	}
}
