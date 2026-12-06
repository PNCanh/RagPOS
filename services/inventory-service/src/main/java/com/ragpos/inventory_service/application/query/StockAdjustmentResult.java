package com.ragpos.inventory_service.application.query;

/** Outcome of approving an adjustment: the request, the ADJUSTMENT ledger row and the balance after it. */
public record StockAdjustmentResult(StockAdjustmentView adjustment, StockTransactionView transaction, BalanceView balance) {
}
