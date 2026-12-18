package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.application.command.ReserveOrderStock.ReserveCommand;
import com.ragpos.inventory_service.application.command.ReserveOrderStock.ReserveCommand.ReserveLine;
import com.ragpos.inventory_service.application.port.out.ReservationStore.*;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.ReleaseReasonCode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Maps the shared-token Order contract onto the same commands as the Inventory API. */
@Service
public class ManageReservations {
	private final OrderAccess store;
	private final ReserveOrderStock reserve;
	private final ReleaseOrderReservation release;
	private final IssueOrderStock issue;

	public ManageReservations(OrderAccess store, ReserveOrderStock reserve, ReleaseOrderReservation release, IssueOrderStock issue) {
		this.store = store;
		this.reserve = reserve;
		this.release = release;
		this.issue = issue;
	}

	public record ReserveRequest(UUID orderId, List<ReservationLine> lines) {}
	public record ReleaseRequest(String reason, UUID orderId, String requestKey, Boolean paymentClosedVerified, String reasonCode) {}
	public record CommitRequest(UUID orderId, UUID operationId, UUID paymentId, Instant paidAt, List<IssueLineInput> items) {}

	private static void requireOrder(String source) {
		if (!"order-service".equals(source)) {
			throw InventoryException.forbidden("INTERNAL_SERVICE_FORBIDDEN", "Chỉ Order được thực hiện thao tác này.");
		}
	}

	public ReservationView reserve(UUID tenant, UUID actor, String source, String key, ReserveRequest request) {
		requireOrder(source);
		if (key == null || key.isBlank()) throw InventoryException.badRequest("MISSING_IDEMPOTENCY_KEY", "Thiếu Idempotency-Key.");
		UUID operation;
		try {
			operation = UUID.fromString(key.trim());
		} catch (IllegalArgumentException ex) {
			throw InventoryException.badRequest("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key phải là operationId UUID.");
		}
		if (request == null || request.lines() == null) throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu lines.");
		var lines = request.lines().stream().map(line -> {
			if (line == null || line.quantityScale() == null
					|| line.expectedUnitPrice() == null || line.unitCode() == null) {
				throw InventoryException.badRequest("PRICE_EVIDENCE_REQUIRED", "Thiếu giá hoặc đơn vị đã xác nhận.");
			}
			return new ReserveLine(line.orderItemId(), line.productId(), line.quantity(), line.unitCode(),
					line.quantityScale(), line.expectedUnitPrice(), line.expectedProductVersion());
		}).toList();
		var result = reserve.execute(new ReserveCommand(tenant, request.orderId(), operation, source, lines));
		return get(tenant, result.reservationId());
	}

	public ReservationView get(UUID tenant, UUID id) {
		return store.find(tenant, id).orElseThrow(() -> InventoryException.notFound("RESERVATION_NOT_FOUND", "Không tìm thấy giữ hàng."));
	}

	public ReservationView release(UUID tenant, UUID actor, String source, UUID id, ReleaseRequest body) {
		requireOrder(source);
		if (body == null || !Boolean.TRUE.equals(body.paymentClosedVerified())) {
			throw InventoryException.conflict("PAYMENT_NOT_CLOSED", "Cần xác nhận đã đóng thu an toàn.");
		}
		release.execute(new ReleaseOrderReservation.ReleaseOrderCommand(tenant, id, body.orderId(), body.requestKey(),
				source, true, ReleaseReasonCode.fromOrderRequest(body.reasonCode()), body.reason(), actor));
		return get(tenant, id);
	}

	public ReservationView guarantee(UUID tenant, UUID actor, String source, UUID id, UUID order, UUID operation) {
		if (!"payment-service".equals(source)) requireOrder(source);
		if (order == null || operation == null) throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu orderId hoặc operationId.");
		return store.guarantee(new GuaranteeCommand(tenant, actor, source, id, order, operation));
	}

	public CommitResult commit(UUID tenant, UUID actor, String source, UUID id, CommitRequest body) {
		requireOrder(source);
		if (body == null || body.paymentId() == null || body.paidAt() == null) {
			throw InventoryException.badRequest("PAYMENT_PROOF_REQUIRED", "Cần paymentId và paidAt.");
		}
		if (!get(tenant, id).orderId().equals(body.orderId())) {
			throw InventoryException.conflict("ORDER_MISMATCH", "Giữ hàng thuộc đơn khác.");
		}
		var result = issue.execute(new IssueOrderStock.IssueOrderCommand(tenant, id, body.orderId(), body.operationId(),
				source, body.paymentId(), body.paidAt(), body.items(), actor));
		var lines = body.items().stream().map(i -> new CommitLine(i.orderItemId(), i.productId(),
				result.orderItemToSaleTxId().get(i.orderItemId()))).toList();
		return new CommitResult(id, body.orderId(), result.stockOperationId(), lines);
	}
}
