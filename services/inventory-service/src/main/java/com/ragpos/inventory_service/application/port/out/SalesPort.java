package com.ragpos.inventory_service.application.port.out;

import java.util.Optional;
import java.util.UUID;

/** What Inventory needs from Sales before freeing an overdue hold (docs/decisions.md: never free paid stock). */
public interface SalesPort {

    /** {@code paymentState} is NONE, PENDING, SUCCEEDED, FAILED or EXPIRED. */
    record OrderPaymentState(UUID orderId, String orderStatus, UUID paymentId, String paymentState) {
    }

    /** Empty when Sales does not know the order. Throws DomainException(503) when Sales cannot be reached. */
    Optional<OrderPaymentState> paymentState(UUID tenantId, UUID orderId);
}
