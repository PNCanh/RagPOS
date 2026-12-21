package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.inventory_service.application.command.IssueOrderStock;
import com.ragpos.inventory_service.application.command.IssueOrderStock.IssueOrderCommand;
import com.ragpos.inventory_service.application.command.ReconcileReservations;
import com.ragpos.inventory_service.application.command.ReleaseOrderReservation;
import com.ragpos.inventory_service.application.command.ReleaseOrderReservation.ReleaseOrderCommand;
import com.ragpos.inventory_service.application.command.ReserveOrderStock;
import com.ragpos.inventory_service.application.command.ReserveOrderStock.ReserveCommand;
import com.ragpos.inventory_service.application.command.ReserveOrderStock.ReserveCommand.ReserveLine;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueLineInput;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.LatePaymentCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.OrderReservationLookupView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReleaseResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationResult;
import com.ragpos.inventory_service.application.query.QueryReservations;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.ReleaseReasonCode;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal Sales/Payment reservation APIs protected by InternalServiceAuthInterceptor (Plan 06 Tasks 1-5).
 */
@RestController
@RequestMapping(value = "/internal/inventory/reservations", headers = "!X-Internal-Token")
public class InternalSalesInventoryController {

	private final ReserveOrderStock reserveOrderStock;
	private final ReleaseOrderReservation releaseOrderReservation;
	private final IssueOrderStock issueOrderStock;
	private final ReconcileReservations reconcileReservations;
	private final QueryReservations queryReservations;

	public InternalSalesInventoryController(
			ReserveOrderStock reserveOrderStock,
			ReleaseOrderReservation releaseOrderReservation,
			IssueOrderStock issueOrderStock,
			ReconcileReservations reconcileReservations,
			QueryReservations queryReservations) {
		this.reserveOrderStock = reserveOrderStock;
		this.releaseOrderReservation = releaseOrderReservation;
		this.issueOrderStock = issueOrderStock;
		this.reconcileReservations = reconcileReservations;
		this.queryReservations = queryReservations;
	}

	@PostMapping
	public ResponseEntity<ReservationResult> reserve(
			HttpServletRequest httpRequest,
			@RequestBody ReserveRequest request) {
		String caller = verifiedCaller(httpRequest, InternalServiceAuthInterceptor.CALLER_ORDER);
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung yêu cầu giữ hàng.");
		}
		List<ReserveLine> lines = request.items() == null
				? List.of()
				: request.items().stream()
						.map(i -> i == null
								? null
								: new ReserveLine(
										i.orderItemId(),
										i.productId(),
										i.quantity(),
										i.unitCode(),
										i.quantityScale() == null ? -1 : i.quantityScale(),
										i.expectedUnitPrice(),
										i.expectedProductVersion()))
						.toList();
		ReservationResult result = reserveOrderStock.execute(new ReserveCommand(
				checkedTenant(httpRequest, request.tenantId()), request.orderId(), request.operationId(), caller, lines));
		return ResponseEntity.ok(result);
	}

	@PostMapping("/{reservationId}/release")
	public ResponseEntity<ReleaseResult> release(
			HttpServletRequest httpRequest,
			@PathVariable UUID reservationId,
			@RequestBody ReleaseRequest request) {
		String caller = verifiedCaller(httpRequest, InternalServiceAuthInterceptor.CALLER_ORDER);
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung yêu cầu giải phóng giữ hàng.");
		}
		ReleaseReasonCode code = ReleaseReasonCode.fromOrderRequest(request.reasonCode());
		boolean closed = Boolean.TRUE.equals(request.paymentClosedVerified());
		ReleaseResult result = releaseOrderReservation.execute(new ReleaseOrderCommand(
				checkedTenant(httpRequest, request.tenantId()),
				reservationId,
				request.orderId(),
				request.requestKey(),
				caller,
				closed,
				code,
				request.reasonDetail(),
				request.actorUserId()));
		return ResponseEntity.ok(result);
	}

	@PostMapping("/{reservationId}/issue")
	public ResponseEntity<IssueResponse> issue(
			HttpServletRequest httpRequest,
			@PathVariable UUID reservationId,
			@RequestBody IssueRequest request) {
		String caller = verifiedCaller(httpRequest, InternalServiceAuthInterceptor.CALLER_ORDER);
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung yêu cầu xuất bán.");
		}
		List<IssueLineInput> lines = request.items() == null
				? List.of()
				: request.items().stream()
						.map(i -> i == null ? null : new IssueLineInput(i.orderItemId(), i.productId(), i.quantity()))
						.toList();
		IssueResult result = issueOrderStock.execute(new IssueOrderCommand(
				checkedTenant(httpRequest, request.tenantId()),
				reservationId,
				request.orderId(),
				request.operationId(),
				caller,
				request.paymentId(),
				request.paidAt(),
				lines));

		List<IssueLineTx> lineTxs = lines.stream()
				.map(i -> new IssueLineTx(
						i.orderItemId(),
						i.productId(),
						result.orderItemToSaleTxId().get(i.orderItemId())))
				.toList();
		return ResponseEntity.ok(new IssueResponse(
				result.stockOperationId(),
				result.reservationId(),
				result.committedAt(),
				lineTxs));
	}

	@PostMapping("/{reservationId}/late-payment-alert")
	public ResponseEntity<Map<String, UUID>> latePaymentAlert(
			HttpServletRequest httpRequest,
			@PathVariable UUID reservationId,
			@RequestBody LatePaymentRequest request) {
		ServiceCallerIdentity identity = (ServiceCallerIdentity) httpRequest.getAttribute(ServiceCallerIdentity.REQUEST_ATTRIBUTE);
		if (identity == null || (!InternalServiceAuthInterceptor.CALLER_ORDER.equals(identity.serviceId())
				&& !InternalServiceAuthInterceptor.CALLER_PAYMENT.equals(identity.serviceId()))) {
			throw InventoryException.forbidden("INTERNAL_SERVICE_FORBIDDEN", "Dịch vụ không có quyền gửi cảnh báo thu muộn.");
		}
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung cảnh báo thu muộn.");
		}
		UUID alertId = reconcileReservations.recordLatePaymentAfterRelease(new LatePaymentCommand(
				checkedTenant(httpRequest, request.tenantId()),
				reservationId,
				request.orderId(),
				request.paymentId(),
				request.paidAt(),
				request.note(),
				identity.serviceId()));
		return ResponseEntity.accepted().body(Map.of("alertId", alertId));
	}

	@GetMapping("/by-order/{orderId}")
	public ResponseEntity<OrderReservationLookupView> findByOrder(
			HttpServletRequest httpRequest,
			@PathVariable UUID orderId,
			@RequestParam("tenantId") UUID tenantId) {
		verifiedCaller(httpRequest, InternalServiceAuthInterceptor.CALLER_ORDER);
		return ResponseEntity.ok(queryReservations.findByOrderId(checkedTenant(httpRequest, tenantId), orderId));
	}

	private static UUID checkedTenant(HttpServletRequest request, UUID tenantId) {
		String header = request.getHeader("X-Tenant-Id");
		if (header != null && (tenantId == null || !tenantId.toString().equalsIgnoreCase(header))) {
			throw InventoryException.forbidden("TENANT_MISMATCH", "Tenant không khớp.");
		}
		return tenantId;
	}

	private static String verifiedCaller(HttpServletRequest req, String requiredCaller) {
		ServiceCallerIdentity identity = (ServiceCallerIdentity) req.getAttribute(ServiceCallerIdentity.REQUEST_ATTRIBUTE);
		if (identity == null || identity.serviceId() == null) {
			throw InventoryException.unauthorized("INVALID_INTERNAL_CREDENTIAL", "Thiếu danh tính dịch vụ nội bộ.");
		}
		if (!requiredCaller.equals(identity.serviceId())) {
			throw InventoryException.forbidden("INTERNAL_SERVICE_FORBIDDEN", "Dịch vụ không được phép gọi endpoint này.");
		}
		return identity.serviceId();
	}

	public record ReserveLineRequest(
			UUID orderItemId,
			UUID productId,
			BigDecimal quantity,
			String unitCode,
			Integer quantityScale,
			BigDecimal expectedUnitPrice,
			Long expectedProductVersion) {
	}

	public record ReserveRequest(
			UUID tenantId,
			UUID orderId,
			UUID operationId,
			List<ReserveLineRequest> items) {
	}

	public record ReleaseRequest(
			UUID tenantId,
			UUID orderId,
			String requestKey,
			Boolean paymentClosedVerified,
			String reasonCode,
			String reasonDetail,
			UUID actorUserId) {
	}

	public record IssueLineRequest(UUID orderItemId, UUID productId, BigDecimal quantity) {
	}

	public record IssueRequest(
			UUID tenantId,
			UUID orderId,
			UUID operationId,
			UUID paymentId,
			Instant paidAt,
			List<IssueLineRequest> items) {
	}

	public record IssueLineTx(UUID orderItemId, UUID productId, UUID saleTransactionId) {
	}

	public record IssueResponse(
			UUID stockOperationId,
			UUID reservationId,
			Instant committedAt,
			List<IssueLineTx> lineTransactions) {
	}

	public record LatePaymentRequest(
			UUID tenantId,
			UUID orderId,
			UUID paymentId,
			Instant paidAt,
			String note) {
	}
}
