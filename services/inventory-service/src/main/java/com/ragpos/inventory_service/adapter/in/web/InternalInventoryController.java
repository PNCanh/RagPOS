package com.ragpos.inventory_service.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ragpos.inventory_service.application.command.InitializeProductBalance;
import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.BalanceStore.PositiveInitResult;
import com.ragpos.inventory_service.application.port.out.BalanceStore.ZeroBalanceResult;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore.InternalOperationView;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore;
import com.ragpos.inventory_service.domain.model.InventoryException;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal Inventory API protected by InternalServiceAuthInterceptor (D3-04, D3-05, Plan 02 Task 3, Plan 04 Task 6).
 */
@Hidden
@RestController
@RequestMapping("/internal/inventory")
public class InternalInventoryController {

	private final InitializeProductBalance initializeProductBalance;
	private final OperationLookupStore operationLookupStore;
	private final StockCountQueryStore stockCountQueryStore;
	private final BalanceStore balanceStore;

	@Autowired
	public InternalInventoryController(
			InitializeProductBalance initializeProductBalance,
			OperationLookupStore operationLookupStore,
			StockCountQueryStore stockCountQueryStore,
			BalanceStore balanceStore) {
		this.initializeProductBalance = initializeProductBalance;
		this.operationLookupStore = operationLookupStore;
		this.stockCountQueryStore = stockCountQueryStore;
		this.balanceStore = balanceStore;
	}

	@PostMapping("/balances/initialize")
	public ResponseEntity<ZeroBalanceResult> initializeZeroBalance(
			HttpServletRequest httpRequest,
			@RequestBody ZeroInitRequest request) {
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung yêu cầu.");
		}
		String caller = verifiedCaller(httpRequest);
		return ResponseEntity.ok(initializeProductBalance.initializeZeroBalance(
				request.tenantId(), request.productId(), request.requestKey(), caller));
	}

	@PostMapping("/initial-stock")
	public ResponseEntity<PositiveInitResult> recordPositiveInitialStock(
			HttpServletRequest httpRequest,
			@RequestBody PositiveInitRequest request) {
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung yêu cầu.");
		}
		String caller = verifiedCaller(httpRequest);
		return ResponseEntity.ok(initializeProductBalance.recordPositiveInitialStock(
				request.tenantId(), request.productId(), request.actorUserId(),
				request.quantity(), request.requestKey(), caller));
	}

	@GetMapping("/operations/{operationType}/{requestKey}")
	public ResponseEntity<?> lookupInternalOperation(
			HttpServletRequest httpRequest,
			@PathVariable String operationType,
			@PathVariable String requestKey,
			@RequestParam("tenantId") UUID tenantId) {
		String caller = verifiedCaller(httpRequest);
		if (InternalServiceAuthInterceptor.CALLER_ORDER.equals(caller)) {
			return ResponseEntity.ok(operationLookupStore.findInternalOrderOp(tenantId, operationType, requestKey));
		}
		if (InternalServiceAuthInterceptor.CALLER_PRODUCT.equals(caller)) {
			return ResponseEntity.ok(operationLookupStore.findInternalInitialStockOp(tenantId, operationType, requestKey));
		}
		throw InventoryException.forbidden("INTERNAL_SERVICE_FORBIDDEN", "Dịch vụ không được phép tra cứu thao tác nội bộ này.");
	}

	/**
	 * Minimal POS pre-sale count-lock and pending-negative-adjustment check for order-service only (SC21, SC22, SC25).
	 * Intentionally omits sessionId, countedBy, cutoffOnHand, actualQuantity, and deltaQuantity.
	 */
	@PostMapping("/products/count-status")
	public ResponseEntity<CountStatusBatchResponse> checkProductCountStatus(
			@RequestBody CountStatusBatchRequest request) {
		if (request == null || request.tenantId() == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu mã hộ kinh doanh để kiểm tra trạng thái kiểm kê.");
		}
		List<UUID> productIds = request.productIds() == null
				? List.of()
				: request.productIds().stream().filter(Objects::nonNull).distinct().toList();
		if (productIds.size() > 500) {
			throw InventoryException.badRequest("TOO_MANY_PRODUCT_IDS", "Mỗi lượt kiểm tra tối đa 500 sản phẩm.");
		}
		if (productIds.isEmpty()) {
			return ResponseEntity.ok(new CountStatusBatchResponse(request.tenantId(), List.of()));
		}

		Map<UUID, Instant> expiries = stockCountQueryStore.findActiveCountExpiries(request.tenantId(), productIds);
		Set<UUID> pendingNegative = balanceStore.findPendingNegativeAdjustmentProductIds(request.tenantId(), productIds);

		List<ProductCountStatusView> items = productIds.stream()
				.map(pid -> {
					Instant expiresAt = expiries.get(pid);
					return new ProductCountStatusView(
							pid,
							expiresAt != null,
							expiresAt,
							pendingNegative.contains(pid));
				})
				.toList();
		return ResponseEntity.ok(new CountStatusBatchResponse(request.tenantId(), items));
	}

	private static String verifiedCaller(HttpServletRequest req) {
		ServiceCallerIdentity identity = (ServiceCallerIdentity) req.getAttribute(ServiceCallerIdentity.REQUEST_ATTRIBUTE);
		if (identity == null || identity.serviceId() == null) {
			throw InventoryException.unauthorized("INVALID_INTERNAL_CREDENTIAL", "Thiếu danh tính dịch vụ nội bộ.");
		}
		return identity.serviceId();
	}

	public record ZeroInitRequest(UUID tenantId, UUID productId, String requestKey) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PositiveInitRequest(
			UUID tenantId,
			UUID productId,
			UUID actorUserId,
			BigDecimal quantity,
			String requestKey) {
	}

	public record CountStatusBatchRequest(UUID tenantId, List<UUID> productIds) {
	}

	public record CountStatusBatchResponse(UUID tenantId, List<ProductCountStatusView> items) {
	}

	public record ProductCountStatusView(
			UUID productId,
			boolean isBeingCounted,
			Instant countSessionExpiresAt,
			boolean hasPendingNegativeAdjustment) {
	}
}
