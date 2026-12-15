package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.inventory_service.adapter.out.client.AuthProfileClient;
import com.ragpos.inventory_service.application.command.ManageCountSession;
import com.ragpos.inventory_service.application.command.OpenCountSession;
import com.ragpos.inventory_service.application.command.SubmitCountResult;
import com.ragpos.inventory_service.application.command.SubmitCountResult.SubmitCommand;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountPreviewResult;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSessionView;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSubmissionResult;
import com.ragpos.inventory_service.application.query.QueryStockCounts;
import com.ragpos.inventory_service.application.query.QueryStockCounts.ActiveSessionResponse;
import com.ragpos.inventory_service.application.query.QueryStockCounts.CountSessionHistoryView;
import com.ragpos.inventory_service.application.query.QueryStockCounts.PagedSessionsView;
import com.ragpos.inventory_service.domain.model.DiscrepancyReason;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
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
 * REST endpoints for single-product blind stock-count sessions and session history (Plan 04 Task 6).
 * Note: Intentionally NOT annotated @Transactional so commit-safe EXPIRED transitions commit independently (F13).
 */
@RestController
@RequestMapping("/api/inventory/counts/sessions")
public class StockCountController {

	public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

	private final AuthProfileClient auth;
	private final OpenCountSession openCountSession;
	private final ManageCountSession manageCountSession;
	private final SubmitCountResult submitCountResult;
	private final QueryStockCounts queryStockCounts;

	public StockCountController(
			AuthProfileClient auth,
			OpenCountSession openCountSession,
			ManageCountSession manageCountSession,
			SubmitCountResult submitCountResult,
			QueryStockCounts queryStockCounts) {
		this.auth = auth;
		this.openCountSession = openCountSession;
		this.manageCountSession = manageCountSession;
		this.submitCountResult = submitCountResult;
		this.queryStockCounts = queryStockCounts;
	}

	@GetMapping("/active")
	public ResponseEntity<ActiveSessionResponse> getActiveSession(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(queryStockCounts.getActiveSession(
				profile.tenantId(), profile.userId(), profile.permissions()));
	}

	@PostMapping
	public ResponseEntity<CountSessionView> openSession(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@RequestBody OpenSessionRequest request) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung mở phiên kiểm kê.");
		}
		CountSessionView view = openCountSession.open(
				profile.tenantId(),
				profile.userId(),
				profile.permissions(),
				request.productId(),
				idempotencyKey,
				request.recountOfAdjustmentId(),
				request.sourceIncidentId());
		return ResponseEntity.status(view.resumedExisting() ? HttpStatus.OK : HttpStatus.CREATED).body(view);
	}

	@PostMapping("/{sessionId}/extend")
	public ResponseEntity<CountSessionView> extendSession(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID sessionId) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(manageCountSession.extend(
				profile.tenantId(), profile.userId(), profile.permissions(), sessionId, idempotencyKey));
	}

	@PostMapping("/{sessionId}/cancel")
	public ResponseEntity<CountSessionView> cancelSession(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID sessionId,
			@RequestBody(required = false) CancelSessionRequest request) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		String reason = request == null ? null : request.reason();
		return ResponseEntity.ok(manageCountSession.cancel(
				profile.tenantId(),
				profile.userId(),
				profile.isOwner(),
				profile.permissions(),
				sessionId,
				reason,
				idempotencyKey));
	}

	@PostMapping("/{sessionId}/preview")
	public ResponseEntity<CountPreviewResult> previewCount(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@PathVariable UUID sessionId,
			@RequestBody PreviewCountRequest request) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu số lượng thực đếm.");
		}
		return ResponseEntity.ok(submitCountResult.previewDelta(
				profile.tenantId(),
				profile.userId(),
				profile.permissions(),
				sessionId,
				request.actualQuantity()));
	}

	@PostMapping("/{sessionId}/submit")
	public ResponseEntity<CountSubmissionResult> submitCount(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID sessionId,
			@RequestBody SubmitCountRequest request) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung gửi kết quả kiểm kê.");
		}
		DiscrepancyReason reasonCode = parseReasonCode(request.reasonCode());
		CountSubmissionResult result = submitCountResult.submit(new SubmitCommand(
				profile.tenantId(),
				profile.userId(),
				profile.isOwner(),
				profile.permissions(),
				sessionId,
				idempotencyKey,
				request.actualQuantity(),
				reasonCode,
				request.note()));
		return ResponseEntity.status(result.newlySubmitted() ? HttpStatus.CREATED : HttpStatus.OK).body(result);
	}

	@GetMapping
	public ResponseEntity<PagedSessionsView> listSessions(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam(value = "productId", required = false) UUID productId,
			@RequestParam(value = "status", required = false) String status,
			@RequestParam(value = "page", defaultValue = "0") int page,
			@RequestParam(value = "size", defaultValue = "20") int size) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(queryStockCounts.listSessions(
				profile.tenantId(),
				profile.userId(),
				profile.isOwner(),
				profile.permissions(),
				productId,
				status,
				page,
				size));
	}

	@GetMapping("/{sessionId}")
	public ResponseEntity<CountSessionHistoryView> getSessionDetail(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@PathVariable UUID sessionId) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(queryStockCounts.getSessionDetail(
				profile.tenantId(),
				profile.userId(),
				profile.isOwner(),
				profile.permissions(),
				sessionId));
	}

	private static DiscrepancyReason parseReasonCode(String raw) {
		if (raw == null || raw.trim().isEmpty()) {
			return null;
		}
		try {
			return DiscrepancyReason.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
		} catch (IllegalArgumentException ex) {
			throw InventoryException.badRequest(
					"INVALID_REASON_CODE",
					"Mã lý do chênh lệch kiểm kê không hợp lệ.",
					Map.of("reasonCode", "Lý do không nằm trong danh sách cho phép."));
		}
	}

	public record OpenSessionRequest(UUID productId, UUID recountOfAdjustmentId, UUID sourceIncidentId) {
	}

	public record CancelSessionRequest(String reason) {
	}

	public record PreviewCountRequest(BigDecimal actualQuantity) {
	}

	public record SubmitCountRequest(BigDecimal actualQuantity, String reasonCode, String note) {
	}
}
