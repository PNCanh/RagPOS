package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.inventory_service.application.port.in.InventoryQueryUseCase;
import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.ReservationHistoryView;
import com.ragpos.inventory_service.application.query.StockTransactionView;
import com.ragpos.inventory_service.domain.model.MovementType;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/** FR-INV07: S ledger (stock_transactions) and R ledger (reservation_history), read-only. */
@RestController
@RequestMapping("/api/inventory")
@RequirePermission("inventory.history.read")
public class InventoryHistoryController {

    private final InventoryQueryUseCase queries;

    public InventoryHistoryController(InventoryQueryUseCase queries) {
        this.queries = queries;
    }

    @GetMapping("/transactions")
    public PageResult<StockTransactionView> transactions(
            AuthenticatedPrincipal principal,
            @RequestParam(required = false) UUID productId,
            @RequestParam(required = false) MovementType type,
            @RequestParam(required = false) UUID actorUserId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return queries.listTransactions(principal.requireTenantId(), productId, type, actorUserId, from, to, page, size);
    }

    @GetMapping("/reservations/history")
    public PageResult<ReservationHistoryView> reservationHistory(
            AuthenticatedPrincipal principal,
            @RequestParam(required = false) UUID productId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return queries.listReservationHistory(principal.requireTenantId(), productId, from, to, page, size);
    }
}
