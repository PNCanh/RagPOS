package com.ragpos.inventory_service.domain.model;

/** Lifecycle of a stock hold (stock_reservations.status). */
public enum ReservationStatus {
    ACTIVE, COMMITTED, RELEASED, EXPIRED
}
