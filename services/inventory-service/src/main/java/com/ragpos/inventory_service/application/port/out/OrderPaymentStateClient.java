package com.ragpos.inventory_service.application.port.out;

import java.util.UUID;

/** Asks order-service whether an order still waits for payment before an overdue hold is expired (design 06 D11). */
public interface OrderPaymentStateClient {

	PaymentStateResult paymentState(UUID tenantId, UUID orderId);

	sealed interface PaymentStateResult permits Found, NotFound, Unreachable {
	}

	record Found(String orderStatus, String paymentState) implements PaymentStateResult {
	}

	/** order-service answered 404 for this tenant/order. */
	record NotFound() implements PaymentStateResult {
	}

	/** Timeout, connection error or any non-404 error status: the hold must not be expired. */
	record Unreachable(String reason) implements PaymentStateResult {
	}
}
