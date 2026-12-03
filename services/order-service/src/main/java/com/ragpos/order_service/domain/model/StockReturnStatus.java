package com.ragpos.order_service.domain.model;

/** Goods side of a return, reported by Inventory when the return receipt is confirmed. */
public enum StockReturnStatus {
    NOT_REQUIRED, PENDING, PARTIAL, RECEIVED
}
