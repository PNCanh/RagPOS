package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.inventory_service.adapter.out.client.AuthProfileClient;
import com.ragpos.inventory_service.application.command.ProcessAdjustmentRequest;
import com.ragpos.inventory_service.application.port.out.AdjustmentStore.AdjustmentDecisionResult;
import com.ragpos.inventory_service.application.query.QueryStockCounts;
import com.ragpos.inventory_service.application.query.QueryStockCounts.AdjustmentHistoryView;
import com.ragpos.inventory_service.application.query.QueryStockCounts.PagedAdjustmentsView;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for stock-count adjustment approval, rejection, withdrawal, and RBAC-scoped queries (Plan 04 Task 6).
 */
@RestController
@RequestMapping("/api/inventory/adjustments")
public class StockAdjustmentController {

	public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

	private final AuthProfileClient auth;
	private final ProcessAdjustmentRequest processAdjustment;
	private final QueryStockCounts queryStockCounts;

	public StockAdjustmentController(
			AuthProfileClient auth,
			ProcessAdjustmentRequest processAdjustment,
			QueryStockCounts queryStockCounts) {
		this.auth = auth;
		this.processAdjustment = processAdjustment;
		this.queryStockCounts = queryStockCounts;
	}

	@GetMapping
	public ResponseEntity<PagedAdjustmentsView> listAdjustments(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam(value = "status", required = false) String status,
			@RequestParam(value = "productId", required = false) UUID productId,
			@RequestParam(value = "page", defaultValue = "0") int page,
			@RequestParam(value = "size", defaultValue = "20") int size) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(queryStockCounts.listAdjustments(
				profile.tenantId(),
				profile.userId(),
				profile.isOwner(),
				profile.permissions(),
				status,
				productId,
				page,
				size));
	}

	@GetMapping("/{adjustmentId}")
	public ResponseEntity<AdjustmentHistoryView> getAdjustmentDetail(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@PathVariable UUID adjustmentId) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(queryStockCounts.getAdjustmentDetail(
				profile.tenantId(),
				profile.userId(),
				profile.isOwner(),
				profile.permissions(),
				adjustmentId));
	}

	@PostMapping("/{adjustmentId}/approve")
	public ResponseEntity<AdjustmentDecisionResult> approve(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID adjustmentId) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(processAdjustment.approve(
				profile.tenantId(),
				profile.userId(),
				profile.isOwner(),
				profile.permissions(),
				adjustmentId,
				idempotencyKey));
	}

	@PostMapping("/{adjustmentId}/reject")
	public ResponseEntity<AdjustmentDecisionResult> reject(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID adjustmentId,
			@RequestBody DecisionReasonRequest request) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu lý do từ chối yêu cầu điều chỉnh.");
		}
		return ResponseEntity.ok(processAdjustment.reject(
				profile.tenantId(),
				profile.userId(),
				profile.isOwner(),
				profile.permissions(),
				adjustmentId,
				request.decisionReason(),
				idempotencyKey));
	}

	@PostMapping("/{adjustmentId}/withdraw")
	public ResponseEntity<AdjustmentDecisionResult> withdraw(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID adjustmentId,
			@RequestBody WithdrawReasonRequest request) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu lý do rút yêu cầu điều chỉnh.");
		}
		return ResponseEntity.ok(processAdjustment.withdraw(
				profile.tenantId(),
				profile.userId(),
				profile.permissions(),
				adjustmentId,
				request.withdrawReason(),
				idempotencyKey));
	}

	public record DecisionReasonRequest(String decisionReason) {
	}

	public record WithdrawReasonRequest(String withdrawReason) {
	}
}
