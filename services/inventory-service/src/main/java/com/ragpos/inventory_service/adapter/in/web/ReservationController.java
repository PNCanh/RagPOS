package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.inventory_service.adapter.out.client.AuthProfileClient;
import com.ragpos.inventory_service.application.command.ReconcileReservations;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ProductReservationsView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.RecheckResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReconciliationQueuePage;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationHistoryPage;
import com.ragpos.inventory_service.application.query.QueryReservations;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public Inventory reservation read/history (`R18`, `K18`) and OWNER reconciliation (`R16`) endpoints.
 * Intentionally exposes NO manual reservation release button or endpoint for warehouse/owner UI (`R18`).
 */
@RestController
@RequestMapping("/api/inventory")
public class ReservationController {

	public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

	private final AuthProfileClient auth;
	private final QueryReservations queryReservations;
	private final ReconcileReservations reconcileReservations;

	public ReservationController(
			AuthProfileClient auth,
			QueryReservations queryReservations,
			ReconcileReservations reconcileReservations) {
		this.auth = auth;
		this.queryReservations = queryReservations;
		this.reconcileReservations = reconcileReservations;
	}

	@GetMapping("/balances/{productId}/reservations")
	public ResponseEntity<ProductReservationsView> getActiveProductReservations(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@PathVariable UUID productId) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(queryReservations.getActiveProductReservations(
				profile.tenantId(), productId, profile.permissions()));
	}

	@GetMapping("/ledger/reservations")
	public ResponseEntity<ReservationHistoryPage> listReservationHistory(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam(value = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
			@RequestParam(value = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
			@RequestParam(value = "productId", required = false) UUID productId,
			@RequestParam(value = "orderId", required = false) UUID orderId,
			@RequestParam(value = "action", required = false) String action,
			@RequestParam(value = "page", defaultValue = "0") int page,
			@RequestParam(value = "size", defaultValue = "20") int size) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(queryReservations.searchReservationHistory(
				profile.tenantId(), profile.permissions(), from, to, productId, orderId, action, page, size));
	}

	@GetMapping("/reconciliations")
	public ResponseEntity<ReconciliationQueuePage> listReconciliations(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam(value = "page", defaultValue = "0") int page,
			@RequestParam(value = "size", defaultValue = "20") int size) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		return ResponseEntity.ok(queryReservations.getReconciliations(
				profile.tenantId(), profile.isOwner(), page, size));
	}

	@PostMapping("/reconciliations/{reservationId}/recheck")
	public ResponseEntity<RecheckResult> recheckReservation(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID reservationId) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (!profile.isOwner()) {
			throw InventoryException.forbidden("FORBIDDEN", "Chỉ Chủ hộ mới được phép kiểm tra lại giữ chỗ chờ đối soát.");
		}
		return ResponseEntity.ok(reconcileReservations.manualRecheck(
				profile.tenantId(), profile.userId(), reservationId, idempotencyKey));
	}
}
