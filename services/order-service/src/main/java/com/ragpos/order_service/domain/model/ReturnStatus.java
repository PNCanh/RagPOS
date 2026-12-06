package com.ragpos.order_service.domain.model;

/**
 * Lifecycle of a return request (FR-POS11). APPROVED waits for the refund, PROCESSING for the goods to come back,
 * COMPLETED once both the money and the stock side are settled.
 */
public enum ReturnStatus {
    REQUESTED, APPROVED, REJECTED, PROCESSING, COMPLETED
}
