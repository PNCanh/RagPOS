package com.ragpos.order_service.application.port.in;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.application.query.CheckoutView;
import com.ragpos.order_service.application.query.OrderView;

import java.math.BigDecimal;
import java.util.UUID;

/** FR-POS07/08: collect the money for a confirmed order and complete it (stock deducted, event emitted). */
public interface OrderCheckoutUseCase {

    /** Starts a CASH or QR collection; cash completes the order at once. */
    CheckoutView startPayment(AuthenticatedPrincipal actor, UUID orderId, String method, BigDecimal cashReceived);

    /** Polled by the POS while a QR is pending; applies a settled payment it finds. */
    CheckoutView paymentStatus(AuthenticatedPrincipal actor, UUID orderId);

    /** Payment Service's callback (internal, idempotent). {@code status} is SUCCEEDED, FAILED or EXPIRED. */
    OrderView applyPaymentResult(UUID tenantId, UUID orderId, UUID paymentId, String status);

    /** Retries the stock deduction of an order that is paid but not yet completed; true when it completed. */
    boolean retryStock(UUID tenantId, UUID orderId);
}
