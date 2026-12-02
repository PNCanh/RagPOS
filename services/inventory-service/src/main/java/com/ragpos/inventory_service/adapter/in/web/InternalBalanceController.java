package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.inventory_service.adapter.in.web.dto.InitializeBalanceRequest;
import com.ragpos.inventory_service.application.port.in.BalanceAdminUseCase;
import com.ragpos.inventory_service.application.port.in.InventoryQueryUseCase;
import com.ragpos.inventory_service.application.query.BalanceView;
import com.ragpos.inventory_service.application.query.PageResult;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Service-to-service balance contract (X-Internal-Token + X-Tenant-Id). Product Service calls
 * {@code POST /internal/balances} when a product is created so stock can be tracked from S = 0.
 */
@RestController
@RequestMapping("/internal/balances")
public class InternalBalanceController {

    private final BalanceAdminUseCase admin;
    private final InventoryQueryUseCase queries;

    public InternalBalanceController(BalanceAdminUseCase admin, InventoryQueryUseCase queries) {
        this.admin = admin;
        this.queries = queries;
    }

    @PostMapping
    public ResponseEntity<BalanceView> initialize(AuthenticatedPrincipal principal,
                                                  @Valid @RequestBody InitializeBalanceRequest body) {
        BalanceView view = admin.initializeBalance(principal.requireTenantId(), body.productId(), body.unitCode(), body.quantityScale());
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping
    public PageResult<BalanceView> lookup(AuthenticatedPrincipal principal,
                                          @RequestParam List<UUID> productIds) {
        return queries.listBalances(principal.requireTenantId(), productIds, false, 0, productIds.size());
    }
}
