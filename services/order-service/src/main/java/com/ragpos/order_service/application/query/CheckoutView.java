package com.ragpos.order_service.application.query;

import com.ragpos.order_service.application.port.out.PaymentPort.PaymentSnapshot;

/** Checkout answer: the order after the step plus the payment it is waiting on (null before any attempt). */
public record CheckoutView(OrderView order, PaymentSnapshot payment) {
}
