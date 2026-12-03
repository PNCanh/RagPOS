package com.ragpos.order_service.domain.model;

/** Money side of a return, mirrored from Payment's refund. */
public enum RefundStatus {
    NONE, PENDING, SUCCEEDED, FAILED
}
