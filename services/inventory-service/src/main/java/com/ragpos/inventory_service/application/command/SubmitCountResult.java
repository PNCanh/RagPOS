package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.port.out.ReturnIncidentLinkPort;
import com.ragpos.inventory_service.application.port.out.StockCountStore;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountPreviewResult;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSubmissionResult;
import com.ragpos.inventory_service.application.port.out.StockCountStore.PreviewOutcome;
import com.ragpos.inventory_service.application.port.out.StockCountStore.SessionProductMeta;
import com.ragpos.inventory_service.application.port.out.StockCountStore.SubmitOutcome;
import com.ragpos.inventory_service.application.port.out.StockCountStore.SubmitPersistenceCommand;
import com.ragpos.inventory_service.application.port.out.TenantApproverDirectory;
import com.ragpos.inventory_service.application.port.out.TenantApproverDirectory.ApproverAvailability;
import com.ragpos.inventory_service.domain.model.DiscrepancyReason;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import com.ragpos.inventory_service.domain.service.StockCountPolicy;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Blind count preview and official count result submission (Plan 04 Task 4: SC05, SC08, SC09, SC19, SC20, SC24, F12, F13).
 */
@Service
public class SubmitCountResult {

	private static final String PERMISSION_COUNT = "inventory.count";

	private final StockCountStore store;
	private final TenantApproverDirectory approverDirectory;
	private final ReturnIncidentLinkPort returnIncidents;

	public SubmitCountResult(
			StockCountStore store,
			TenantApproverDirectory approverDirectory,
			ReturnIncidentLinkPort returnIncidents) {
		this.store = store;
		this.approverDirectory = approverDirectory;
		this.returnIncidents = returnIncidents;
	}

	public CountPreviewResult previewDelta(
			UUID tenantId,
			UUID actorUserId,
			Set<String> permissions,
			UUID sessionId,
			BigDecimal rawActualQuantity) {
		if (tenantId == null || actorUserId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người dùng hoặc hộ kinh doanh.");
		}
		if (permissions == null || !permissions.contains(PERMISSION_COUNT)) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền thực hiện kiểm kê tồn kho.");
		}
		if (sessionId == null) {
			throw InventoryException.badRequest("SESSION_REQUIRED", "Mã phiên kiểm kê là bắt buộc.");
		}

		SessionProductMeta meta = requireOwnedOpenMeta(tenantId, actorUserId, sessionId);
		BigDecimal normalizedActual = InventoryRules.validateNonNegativeQuantity(
				rawActualQuantity, meta.quantityScale(), "actualQuantity", "Số lượng thực đếm");

		PreviewOutcome outcome = store.previewCount(tenantId, actorUserId, sessionId, normalizedActual);
		if (outcome instanceof PreviewOutcome.Expired) {
			throw InventoryException.conflict(
					"SESSION_EXPIRED", "Phiên kiểm kê đã hết hạn, không thể đối chiếu số liệu.");
		}
		return ((PreviewOutcome.Ready) outcome).preview();
	}

	public CountSubmissionResult submit(SubmitCommand cmd) {
		if (cmd == null || cmd.tenantId() == null || cmd.actorUserId() == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người dùng hoặc hộ kinh doanh.");
		}
		if (cmd.permissions() == null || !cmd.permissions().contains(PERMISSION_COUNT)) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền gửi kết quả kiểm kê.");
		}
		if (cmd.sessionId() == null) {
			throw InventoryException.badRequest("SESSION_REQUIRED", "Mã phiên kiểm kê là bắt buộc.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(cmd.requestKey());

		SessionProductMeta meta = store.findSessionProductMeta(cmd.tenantId(), cmd.sessionId())
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		if (!meta.countedBy().equals(cmd.actorUserId())) {
			throw InventoryException.forbidden("FORBIDDEN", "Chỉ người mở phiên mới được gửi kết quả kiểm kê.");
		}

		BigDecimal normalizedActual = InventoryRules.validateNonNegativeQuantity(
				cmd.actualQuantity(), meta.quantityScale(), "actualQuantity", "Số lượng thực đếm");
		BigDecimal expectedDelta = normalizedActual.subtract(meta.cutoffOnHand());
		StockCountPolicy.validateDiscrepancyReason(expectedDelta, cmd.reasonCode(), cmd.note());
		String normalizedNote = InventoryRules.normalizeOptionalBounded(
				cmd.note(), 500, "note", "Ghi chú kiểm kê");

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("sessionId", cmd.sessionId());
		payload.put("actualQuantity", normalizedActual);
		payload.put("reasonCode", cmd.reasonCode() == null ? null : cmd.reasonCode().name());
		payload.put("note", normalizedNote);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.SUBMIT_COUNT, cmd.sessionId(), "submit_count", payload);

		boolean createAdjustmentIfMismatch = false;
		String approvalBlockedReason = null;
		if (expectedDelta.compareTo(BigDecimal.ZERO) != 0) {
			if (cmd.isOwner()) {
				// XN-AUTH-05 external lookup MUST run outside DB TX.
				// Never lose a valid count if Auth lacks the endpoint or no other OWNER exists.
				ApproverAvailability availability = approverDirectory.checkOtherOwnerApprover(
						cmd.tenantId(), cmd.actorUserId());
				if (availability instanceof ApproverAvailability.Available) {
					createAdjustmentIfMismatch = true;
				} else if (availability instanceof ApproverAvailability.NoneFound) {
					approvalBlockedReason = "NO_OTHER_OWNER_APPROVER";
				} else {
					approvalBlockedReason = "APPROVER_VERIFICATION_UNAVAILABLE";
				}
			} else {
				createAdjustmentIfMismatch = true;
			}
		}

		SubmitOutcome outcome = store.submitCount(new SubmitPersistenceCommand(
				cmd.tenantId(),
				cmd.actorUserId(),
				cmd.sessionId(),
				requestKey,
				requestHash,
				normalizedActual,
				cmd.reasonCode(),
				normalizedNote,
				createAdjustmentIfMismatch,
				approvalBlockedReason));

		if (outcome instanceof SubmitOutcome.Expired) {
			throw InventoryException.conflict(
					"SESSION_EXPIRED", "Phiên kiểm kê đã hết hạn, không thể gửi kết quả.");
		}
		CountSubmissionResult res = ((SubmitOutcome.Submitted) outcome).result();
		if ("COMPLETED".equals(res.sessionStatus()) && res.sourceIncidentId() != null && res.countId() != null) {
			// D9-03: Never gate recovery on newlySubmitted=true; idempotent hook ensures replay heals missed links.
			returnIncidents.attachCompletedCount(cmd.tenantId(), res.sourceIncidentId(), res.countId());
		}
		return res;
	}

	private SessionProductMeta requireOwnedOpenMeta(UUID tenantId, UUID actorUserId, UUID sessionId) {
		SessionProductMeta meta = store.findSessionProductMeta(tenantId, sessionId)
				.orElseThrow(() -> InventoryException.notFound(
						"COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		if (!meta.countedBy().equals(actorUserId)) {
			throw InventoryException.forbidden("FORBIDDEN", "Chỉ người mở phiên mới được thao tác phiên kiểm kê này.");
		}
		if ("COMPLETED".equals(meta.status()) || "CANCELLED".equals(meta.status())) {
			throw InventoryException.conflict(
					"SESSION_ALREADY_CLOSED", "Phiên kiểm kê đã kết thúc (" + meta.status() + ").");
		}
		if ("EXPIRED".equals(meta.status())) {
			throw InventoryException.conflict(
					"SESSION_EXPIRED", "Phiên kiểm kê đã hết hạn, không thể thao tác.");
		}
		return meta;
	}

	public record SubmitCommand(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions,
			UUID sessionId,
			String requestKey,
			BigDecimal actualQuantity,
			DiscrepancyReason reasonCode,
			String note) {
	}
}
