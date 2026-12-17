package com.ragpos.inventory_service.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface OrderNotificationClient {

	boolean isConfigured();

	void notifyReservationExpired(
			UUID eventId,
			UUID tenantId,
			UUID reservationId,
			UUID orderId,
			Instant expiredAt);
}
