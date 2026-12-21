package com.ragpos.inventory_service.application.port.out;

import java.util.UUID;

public interface OrderPaymentReconciliationClient {

	VerificationOutcome verifyAndCloseUnpaid(UUID tenantId, UUID orderId, UUID reservationId, String closeKey);

	enum VerificationOutcome {
		CLOSED_UNPAID,
		PAID,
		UNKNOWN,
		INDETERMINATE
	}
}
