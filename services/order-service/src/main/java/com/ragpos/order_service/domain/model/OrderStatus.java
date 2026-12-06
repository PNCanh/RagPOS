package com.ragpos.order_service.domain.model;

/** POS order lifecycle (SRS 3.2.4.1). */
public enum OrderStatus {
    DRAFT, AWAITING_PAYMENT, PAID_PENDING_STOCK, COMPLETED, CANCELLED, RETURN_PROCESSING, PARTIALLY_RETURNED, RETURNED
}
