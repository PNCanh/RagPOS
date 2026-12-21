package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.inventory_service.application.command.ManageReservations;
import com.ragpos.inventory_service.application.command.ManageReservations.ReserveRequest;
import com.ragpos.inventory_service.application.port.out.ReservationStore.CommitResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationView;
import com.ragpos.inventory_service.application.command.ManageReservations.CommitRequest;
import com.ragpos.inventory_service.application.command.ManageReservations.ReleaseRequest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stock holds for order-service and payment-service (design 06 §2). Protected by the ragpos-common shared-secret
 * filter (X-Internal-Token); tenant comes from X-Tenant-Id. Excluded from the legacy credential-map interceptor.
 */
@RestController
@RequestMapping(value = "/internal/inventory/reservations", headers = "X-Internal-Token")
public class InternalReservationController {

	public static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

	private final ManageReservations reservations;

	public InternalReservationController(ManageReservations reservations) {
		this.reservations = reservations;
	}


	public record GuaranteeRequest(UUID orderId, UUID operationId) {
	}


	@PostMapping
	public ResponseEntity<ReservationView> reserve(
			AuthenticatedPrincipal principal,
			@RequestHeader(value = IDEMPOTENCY_HEADER, required = false) String idempotencyKey,
			@RequestBody ReserveRequest body) {
		ReservationView view = reservations.reserve(principal.requireTenantId(), principal.userId(),
				principal.sourceService(), idempotencyKey, body);
		return ResponseEntity.status(HttpStatus.CREATED).body(view);
	}

	@GetMapping("/{reservationId}")
	public ReservationView get(AuthenticatedPrincipal principal, @PathVariable UUID reservationId) {
		return reservations.get(principal.requireTenantId(), reservationId);
	}

	@PostMapping("/{reservationId}/release")
	public ReservationView release(
			AuthenticatedPrincipal principal,
			@PathVariable UUID reservationId,
			@RequestBody(required = false) ReleaseRequest body) {
		return reservations.release(principal.requireTenantId(), principal.userId(), principal.sourceService(),
				reservationId, body);
	}

	@PostMapping("/{reservationId}/guarantee")
	public ReservationView guarantee(
			AuthenticatedPrincipal principal,
			@PathVariable UUID reservationId,
			@RequestBody(required = false) GuaranteeRequest body) {
		return reservations.guarantee(principal.requireTenantId(), principal.userId(), principal.sourceService(),
				reservationId, body == null ? null : body.orderId(), body == null ? null : body.operationId());
	}

	@PostMapping("/{reservationId}/commit")
	public CommitResult commit(
			AuthenticatedPrincipal principal,
			@PathVariable UUID reservationId,
			@RequestBody(required = false) CommitRequest body) {
		return reservations.commit(principal.requireTenantId(), principal.userId(), principal.sourceService(),
				reservationId, body);
	}
}
