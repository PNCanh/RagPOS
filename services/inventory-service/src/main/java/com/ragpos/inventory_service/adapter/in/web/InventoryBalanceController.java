package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.inventory_service.adapter.in.web.dto.SetMinimumRequest;
import com.ragpos.inventory_service.application.port.in.BalanceAdminUseCase;
import com.ragpos.inventory_service.application.port.in.InventoryQueryUseCase;
import com.ragpos.inventory_service.application.query.BalanceSummary;
import com.ragpos.inventory_service.application.query.BalanceView;
import com.ragpos.inventory_service.application.query.PageResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** FR-INV01 stock lookup and FR-INV06 threshold, scoped to the caller's tenant. */
@RestController
@RequestMapping("/api/inventory/balances")
public class InventoryBalanceController {

    private final InventoryQueryUseCase queries;
    private final BalanceAdminUseCase admin;

    public InventoryBalanceController(InventoryQueryUseCase queries, BalanceAdminUseCase admin) {
        this.queries = queries;
        this.admin = admin;
    }

    @GetMapping
    @RequirePermission("inventory.read")
    public PageResult<BalanceView> list(
            AuthenticatedPrincipal principal,
            @RequestParam(required = false) List<UUID> productIds,
            @RequestParam(defaultValue = "false") boolean lowStock,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return queries.listBalances(principal.requireTenantId(), productIds, lowStock, page, size);
    }

    @GetMapping("/summary")
    @RequirePermission("inventory.read")
    public BalanceSummary summary(AuthenticatedPrincipal principal) {
        return queries.summarize(principal.requireTenantId());
    }

    @GetMapping("/{productId}")
    @RequirePermission("inventory.read")
    public BalanceView get(AuthenticatedPrincipal principal, @PathVariable UUID productId) {
        return queries.getBalance(principal.requireTenantId(), productId);
    }

    @PutMapping("/{productId}/minimum")
    @RequirePermission("inventory.threshold.manage")
    public BalanceView setMinimum(AuthenticatedPrincipal principal, @PathVariable UUID productId,
                                  @RequestBody SetMinimumRequest body) {
        return admin.setMinimumQuantity(principal.requireTenantId(), productId, body.minimumQuantity());
    }
}
