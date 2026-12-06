package com.ragpos.inventory_service.domain.model;

/** Kinds of reserved-quantity (R) changes recorded in reservation_history. */
public enum ReservationAction {
    RESERVE, RELEASE, COMMIT, EXPIRE, RECONCILE
}
