package com.ragpos.order_service.application.command;

import java.time.Instant;
import java.util.UUID;

/** Applies Inventory's expiry notification after it has verified that payment is closed. */
public interface ApplyReservationExpired {

    void receive(Event event);

    record Event(UUID tenantId, UUID eventId, UUID orderId, UUID reservationId, Instant expiredAt) {
    }
}
