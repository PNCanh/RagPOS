package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.inventory_service.adapter.in.web.dto.ReservationRequests.Commit;
import com.ragpos.inventory_service.adapter.in.web.dto.ReservationRequests.Release;
import com.ragpos.inventory_service.adapter.in.web.dto.ReservationRequests.Reserve;
import com.ragpos.inventory_service.application.command.ReserveCommand;
import com.ragpos.inventory_service.application.port.in.ReservationUseCase;
import com.ragpos.inventory_service.application.query.CommitResult;
import com.ragpos.inventory_service.application.query.ReservationView;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Sales ⇄ Inventory hold contract (docs/api-contracts.md). Internal token only. A retried reserve for the same
 * order gets its ACTIVE hold back; commit is idempotent on the Idempotency-Key (Sales sends the order id).
 */
@RestController
@RequestMapping("/internal/reservations")
public class InternalReservationController {

    private final ReservationUseCase reservations;

    public InternalReservationController(ReservationUseCase reservations) {
        this.reservations = reservations;
    }

    @PostMapping
    public ResponseEntity<ReservationView> reserve(AuthenticatedPrincipal principal,
                                                   @RequestHeader(value = StockMovementController.IDEMPOTENCY_HEADER, required = false) String idempotencyKey,
                                                   @Valid @RequestBody Reserve body) {
        ReserveCommand command = new ReserveCommand(body.orderId(),
                body.lines().stream().map(l -> new ReserveCommand.Line(l.orderItemId(), l.productId(), l.quantity())).toList());
        ReservationView view = reservations.reserve(principal.requireTenantId(), principal.userId(), idempotencyKey, command);
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping("/{reservationId}")
    public ReservationView get(AuthenticatedPrincipal principal, @PathVariable UUID reservationId) {
        return reservations.get(principal.requireTenantId(), reservationId);
    }

    @PostMapping("/{reservationId}/release")
    public ReservationView release(AuthenticatedPrincipal principal, @PathVariable UUID reservationId,
                                   @RequestBody(required = false) Release body) {
        return reservations.release(principal.requireTenantId(), principal.userId(), reservationId, body == null ? null : body.reason());
    }

    @PostMapping("/{reservationId}/commit")
    public CommitResult commit(AuthenticatedPrincipal principal, @PathVariable UUID reservationId,
                               @RequestHeader(StockMovementController.IDEMPOTENCY_HEADER) String idempotencyKey,
                               @RequestBody(required = false) Commit body) {
        return reservations.commit(principal.requireTenantId(), principal.userId(), idempotencyKey, reservationId,
                body == null ? null : body.orderId());
    }
}
