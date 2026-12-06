package com.ragpos.inventory_service.application.query;

/** Outcome of a stock-in/stock-out: the ledger row written and the balance after it. Stored as the idempotent result. */
public record StockMovementResult(StockTransactionView transaction, BalanceView balance) {
}
