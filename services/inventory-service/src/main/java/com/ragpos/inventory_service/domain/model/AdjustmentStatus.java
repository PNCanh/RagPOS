package com.ragpos.inventory_service.domain.model;

/** Lifecycle of a stock adjustment request (FR-INV05): requested by the warehouse, decided by someone else. */
public enum AdjustmentStatus {
    PENDING, APPROVED, REJECTED
}
