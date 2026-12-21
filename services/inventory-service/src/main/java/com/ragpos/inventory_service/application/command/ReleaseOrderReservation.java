package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReleaseCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReleaseResult;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.model.ReleaseReasonCode;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Releases held inventory ONLY when Order confirms unpaid payment closure (R08, R11).
 */
@Service
public class ReleaseOrderReservation {

	private final ReservationStore store;
	private final Clock clock;

	@Autowired
	public ReleaseOrderReservation(ReservationStore store, Clock clock) {
		this.store = store;
		this.clock = clock;
	}

	public ReleaseOrderReservation(ReservationStore store, ObjectMapper ignoredMapper, Clock clock) {
		this(store, clock);
	}

	public ReleaseResult execute(ReleaseOrderCommand cmd) {
		if (cmd == null || cmd.tenantId() == null || cmd.reservationId() == null || cmd.orderId() == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu thông tin giữ chỗ hoặc đơn hàng.");
		}
		if (cmd.callerService() == null || cmd.callerService().isBlank()) {
			throw InventoryException.unauthorized("INVALID_INTERNAL_CREDENTIAL", "Thiếu danh tính dịch vụ gọi.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(cmd.requestKey());
		if (!cmd.paymentClosedVerified()) {
			throw InventoryException.conflict(
					"PAYMENT_NOT_CLOSED",
					"Chỉ được giải phóng giữ hàng sau khi đã xác minh khóa thu tiền đơn chưa thanh toán.");
		}
		if (cmd.reasonCode() == null) {
			throw InventoryException.badRequest("INVALID_RELEASE_REASON_CODE", "Thiếu mã lý do giải phóng giữ hàng.");
		}
		if (cmd.reasonDetail() == null || cmd.reasonDetail().trim().isEmpty()) {
			throw InventoryException.badRequest("RELEASE_REASON_REQUIRED", "Lý do giải phóng giữ hàng không được để trống.");
		}
		String reasonDetail = cmd.reasonDetail().trim();
		if (reasonDetail.length() > 500) {
			throw InventoryException.badRequest("RELEASE_REASON_TOO_LONG", "Lý do giải phóng giữ hàng tối đa 500 ký tự.");
		}

		Map<String, Object> canonical = new LinkedHashMap<>();
		canonical.put("reservationId", cmd.reservationId().toString());
		canonical.put("orderId", cmd.orderId().toString());
		canonical.put("paymentClosedVerified", true);
		canonical.put("reasonCode", cmd.reasonCode().name());
		canonical.put("reasonDetail", reasonDetail);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.RELEASE_RESERVATION, cmd.reservationId(), "RELEASE", canonical);

		return store.release(new ReleaseCommand(
				cmd.tenantId(),
				cmd.reservationId(),
				cmd.orderId(),
				requestKey,
				requestHash,
				cmd.callerService(),
				true,
				cmd.reasonCode(),
				reasonDetail,
				cmd.actorUserId(),
				clock.instant()));
	}

	public record ReleaseOrderCommand(
			UUID tenantId,
			UUID reservationId,
			UUID orderId,
			String requestKey,
			String callerService,
			boolean paymentClosedVerified,
			ReleaseReasonCode reasonCode,
			String reasonDetail,
			UUID actorUserId) {
	}
}
