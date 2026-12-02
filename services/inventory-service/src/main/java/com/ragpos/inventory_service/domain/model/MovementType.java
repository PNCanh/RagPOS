package com.ragpos.inventory_service.domain.model;

/** Kinds of on-hand (S) changes recorded in stock_transactions. */
public enum MovementType {
    STOCK_IN, STOCK_OUT, ADJUSTMENT, SALE_OUT, RETURN_IN
}
