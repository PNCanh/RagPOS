package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.port.out.AdjustmentStore;
import com.ragpos.inventory_service.application.port.out.AdjustmentStore.AdjustmentDecisionResult;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Approves, rejects, or withdraws stock adjustment requests from stock counts (Plan 04 Task 5: FR-INV05, SC04, SC13, SC15, SC18).
 */
@Service
public class ProcessAdjustmentRequest {

	private static final String PERMISSION_APPROVE = "inventory.adjust.approve";
	private static final String PERMISSION_COUNT = "inventory.count";

	private final AdjustmentStore store;

	public ProcessAdjustmentRequest(AdjustmentStore store) {
		this.store = store;
	}

	public AdjustmentDecisionResult approve(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions,
			UUID adjustmentId,
			String rawRequestKey) {
		if (tenantId == null || actorUserId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người dùng hoặc hộ kinh doanh.");
		}
		if (!isOwner || permissions == null || !permissions.contains(PERMISSION_APPROVE)) {
			throw InventoryException.forbidden("FORBIDDEN", "Chỉ Chủ hộ có quyền duyệt điều chỉnh mới được phê duyệt.");
		}
		if (adjustmentId == null) {
			throw InventoryException.badRequest("ADJUSTMENT_REQUIRED", "Mã yêu cầu điều chỉnh là bắt buộc.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.APPROVE_ADJUSTMENT, adjustmentId, "approve_adjustment",
				Map.of("adjustmentId", adjustmentId));
		return store.approve(tenantId, actorUserId, adjustmentId, requestKey, requestHash);
	}

	public AdjustmentDecisionResult reject(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions,
			UUID adjustmentId,
			String rawDecisionReason,
			String rawRequestKey) {
		if (tenantId == null || actorUserId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người dùng hoặc hộ kinh doanh.");
		}
		if (!isOwner || permissions == null || !permissions.contains(PERMISSION_APPROVE)) {
			throw InventoryException.forbidden("FORBIDDEN", "Chỉ Chủ hộ có quyền duyệt điều chỉnh mới được từ chối.");
		}
		if (adjustmentId == null) {
			throw InventoryException.badRequest("ADJUSTMENT_REQUIRED", "Mã yêu cầu điều chỉnh là bắt buộc.");
		}
		String decisionReason = InventoryRules.normalizeOptionalBounded(
				rawDecisionReason, 500, "decisionReason", "Lý do từ chối điều chỉnh");
		if (decisionReason == null) {
			throw InventoryException.badRequest(
					"DECISION_REASON_REQUIRED",
					"Khi từ chối yêu cầu điều chỉnh bắt buộc nhập lý do.",
					Map.of("decisionReason", "Lý do từ chối không được để trống."));
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("adjustmentId", adjustmentId);
		payload.put("decisionReason", decisionReason);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.REJECT_ADJUSTMENT, adjustmentId, "reject_adjustment", payload);
		return store.reject(tenantId, actorUserId, adjustmentId, decisionReason, requestKey, requestHash);
	}

	public AdjustmentDecisionResult withdraw(
			UUID tenantId,
			UUID actorUserId,
			Set<String> permissions,
			UUID adjustmentId,
			String rawWithdrawReason,
			String rawRequestKey) {
		if (tenantId == null || actorUserId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người dùng hoặc hộ kinh doanh.");
		}
		if (permissions == null || !permissions.contains(PERMISSION_COUNT)) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền rút yêu cầu điều chỉnh tồn kho.");
		}
		if (adjustmentId == null) {
			throw InventoryException.badRequest("ADJUSTMENT_REQUIRED", "Mã yêu cầu điều chỉnh là bắt buộc.");
		}
		String withdrawReason = InventoryRules.normalizeOptionalBounded(
				rawWithdrawReason, 500, "withdrawReason", "Lý do rút yêu cầu");
		if (withdrawReason == null) {
			throw InventoryException.badRequest(
					"WITHDRAW_REASON_REQUIRED",
					"Khi rút yêu cầu điều chỉnh bắt buộc nhập lý do.",
					Map.of("withdrawReason", "Lý do rút yêu cầu không được để trống."));
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("adjustmentId", adjustmentId);
		payload.put("withdrawReason", withdrawReason);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.WITHDRAW_ADJUSTMENT, adjustmentId, "withdraw_adjustment", payload);
		return store.withdraw(tenantId, actorUserId, adjustmentId, withdrawReason, requestKey, requestHash);
	}
}
