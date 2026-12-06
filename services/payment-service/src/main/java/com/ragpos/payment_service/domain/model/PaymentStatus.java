package com.ragpos.payment_service.domain.model;

/** payments.status (SRS 5.2.6.1). There is no CANCELLED: a pending QR that is abandoned becomes EXPIRED. */
public enum PaymentStatus {
    PENDING, SUCCEEDED, FAILED, EXPIRED, REFUND_PENDING, REFUNDED;

    public boolean isCollected() {
        return this == SUCCEEDED || this == REFUND_PENDING || this == REFUNDED;
    }
}
