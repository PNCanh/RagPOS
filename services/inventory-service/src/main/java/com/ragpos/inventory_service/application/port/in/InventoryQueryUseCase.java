package com.ragpos.inventory_service.application.port.in;

import com.ragpos.inventory_service.application.query.BalanceSummary;
import com.ragpos.inventory_service.application.query.BalanceView;
import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.ReservationHistoryView;
import com.ragpos.inventory_service.application.query.StockTransactionView;
import com.ragpos.inventory_service.domain.model.MovementType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** FR-INV01 (balances, low stock) and FR-INV07 (ledgers). Read-only. */
public interface InventoryQueryUseCase {

    PageResult<BalanceView> listBalances(UUID tenantId, List<UUID> productIds, boolean lowStockOnly, int page, int size);

    BalanceView getBalance(UUID tenantId, UUID productId);

    BalanceSummary summarize(UUID tenantId);

    PageResult<StockTransactionView> listTransactions(UUID tenantId, UUID productId, MovementType type, UUID actorUserId,
                                                      Instant from, Instant to, int page, int size);

    PageResult<ReservationHistoryView> listReservationHistory(UUID tenantId, UUID productId, Instant from, Instant to,
                                                              int page, int size);
}
