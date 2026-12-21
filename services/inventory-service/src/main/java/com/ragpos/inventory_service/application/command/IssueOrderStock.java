package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueLineInput;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueOutcome;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueResult;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Commits sales stock (`SALE_OUT`, subtracting both S and R) after payment succeeds (R06, R10, R12, F13).
 * Runs WITHOUT @Transactional so IssueOutcome.MismatchRecorded commits before throwing 409 RESERVATION_LINE_MISMATCH.
 */
@Service
public class IssueOrderStock {

	private final ReservationStore store;
	private final Clock clock;

	public IssueOrderStock(ReservationStore store) {
		this(store, Clock.systemUTC());
	}

	@Autowired
	public IssueOrderStock(ReservationStore store, Clock clock) {
		this.store = store;
		this.clock = clock;
	}

	public IssueResult execute(IssueOrderCommand cmd) {
		if (cmd == null || cmd.tenantId() == null || cmd.reservationId() == null
				|| cmd.orderId() == null || cmd.operationId() == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu thông tin giữ chỗ, đơn hàng hoặc khóa thao tác.");
		}
		if (cmd.callerService() == null || cmd.callerService().isBlank()) {
			throw InventoryException.unauthorized("INVALID_INTERNAL_CREDENTIAL", "Thiếu danh tính dịch vụ gọi.");
		}
		if (cmd.paymentId() == null || cmd.paidAt() == null) {
			throw InventoryException.badRequest("PAYMENT_PROOF_REQUIRED", "Bắt buộc có paymentId và paidAt khi xuất bán.");
		}
		if (cmd.items() == null || cmd.items().isEmpty()) {
			throw InventoryException.badRequest("ITEMS_REQUIRED", "Danh sách dòng xuất bán không được trống.");
		}
		for (int i = 0; i < cmd.items().size(); i++) {
			IssueLineInput li = cmd.items().get(i);
			if (li == null || li.orderItemId() == null || li.productId() == null
					|| li.quantity() == null || li.quantity().compareTo(BigDecimal.ZERO) <= 0) {
				throw InventoryException.badRequest("INVALID_LINE", "Dòng xuất bán không hợp lệ ở vị trí " + (i + 1));
			}
		}

		Map<String, Object> canonical = new LinkedHashMap<>();
		canonical.put("reservationId", cmd.reservationId().toString());
		canonical.put("orderId", cmd.orderId().toString());
		canonical.put("paymentId", cmd.paymentId().toString());
		canonical.put("paidAt", cmd.paidAt().toString());
		List<Map<String, Object>> itemList = new ArrayList<>(cmd.items().size());
		for (IssueLineInput li : cmd.items()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("orderItemId", li.orderItemId().toString());
			m.put("productId", li.productId().toString());
			m.put("quantity", li.quantity().stripTrailingZeros().toPlainString());
			itemList.add(m);
		}
		canonical.put("items", itemList);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.ISSUE_ORDER, cmd.reservationId(), "ISSUE", canonical);

		IssueOutcome outcome = store.issue(new IssueCommand(
				cmd.tenantId(),
				cmd.reservationId(),
				cmd.orderId(),
				cmd.operationId(),
				requestHash,
				cmd.callerService(),
				cmd.paymentId(),
				cmd.paidAt(),
				cmd.items(), cmd.actorUserId(),
				clock.instant()));

		if (outcome instanceof IssueOutcome.Committed committed) {
			return committed.result();
		}
		if (outcome instanceof IssueOutcome.MismatchRecorded mismatch) {
			// F13: Transaction has already committed requires_reconciliation=true + reservation_reconciliations(ISSUE_MISMATCH).
			throw InventoryException.conflict("RESERVATION_LINE_MISMATCH", mismatch.message());
		}
		throw InventoryException.serviceUnavailable("ISSUE_STATE_UNKNOWN", "Không xác định kết quả xuất bán.");
	}

	public record IssueOrderCommand(
			UUID tenantId,
			UUID reservationId,
			UUID orderId,
			UUID operationId,
			String callerService,
			UUID paymentId,
			Instant paidAt,
			List<IssueLineInput> items, UUID actorUserId) {
		public IssueOrderCommand(UUID tenantId, UUID reservationId, UUID orderId, UUID operationId,
				String caller, UUID paymentId, Instant paidAt, List<IssueLineInput> items) {
			this(tenantId, reservationId, orderId, operationId, caller, paymentId, paidAt, items, null);
		}
	}
}
