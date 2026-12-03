package com.ragpos.inventory_service.application.port.in;

import com.ragpos.inventory_service.application.command.ReserveCommand;
import com.ragpos.inventory_service.application.query.CommitResult;
import com.ragpos.inventory_service.application.query.ReservationView;

import java.util.UUID;

/** FR-INV08 (hold, release, expire) and FR-INV09 (commit = SALE_OUT) for Sales. */
public interface ReservationUseCase {

    ReservationView reserve(UUID tenantId, UUID actorUserId, String idempotencyKey, ReserveCommand command);

    ReservationView get(UUID tenantId, UUID reservationId);

    ReservationView release(UUID tenantId, UUID actorUserId, UUID reservationId, String reason);

    CommitResult commit(UUID tenantId, UUID actorUserId, String idempotencyKey, UUID reservationId, UUID orderId);

    /** Processes one overdue hold; returns true when its state changed. Called by the expiry scheduler. */
    boolean expireIfDue(UUID tenantId, UUID reservationId);
}
