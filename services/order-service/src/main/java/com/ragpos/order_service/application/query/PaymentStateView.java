package com.ragpos.order_service.application.query;

import com.ragpos.order_service.domain.model.OrderStatus;

import java.util.UUID;

/**
 * Answer for Inventory's expiry scheduler (decision: a lapsed hold is only released when no money is
 * collected). {@code paymentState} is NONE, PENDING, SUCCEEDED, FAILED or EXPIRED.
 */
public record PaymentStateView(UUID orderId, OrderStatus orderStatus, UUID paymentId, String paymentState) {
}
