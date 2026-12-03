package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.inventory_service.adapter.in.web.dto.StockMovementRequest;
import com.ragpos.inventory_service.application.command.StockMovementCommand;
import com.ragpos.inventory_service.application.port.in.StockMovementUseCase;
import com.ragpos.inventory_service.application.query.StockMovementResult;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** FR-INV02 / FR-INV03 manual stock movements. Clients send a fresh Idempotency-Key per movement and reuse it on retry. */
@RestController
@RequestMapping("/api/inventory")
public class StockMovementController {

    public static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private final StockMovementUseCase movements;

    public StockMovementController(StockMovementUseCase movements) {
        this.movements = movements;
    }

    @PostMapping("/stock-in")
    @RequirePermission("inventory.stock_in")
    public StockMovementResult stockIn(AuthenticatedPrincipal principal,
                                       @RequestHeader(IDEMPOTENCY_HEADER) String idempotencyKey,
                                       @Valid @RequestBody StockMovementRequest body) {
        return movements.stockIn(principal.requireTenantId(), principal.userId(), idempotencyKey, toCommand(body));
    }

    @PostMapping("/stock-out")
    @RequirePermission("inventory.stock_out")
    public StockMovementResult stockOut(AuthenticatedPrincipal principal,
                                        @RequestHeader(IDEMPOTENCY_HEADER) String idempotencyKey,
                                        @Valid @RequestBody StockMovementRequest body) {
        return movements.stockOut(principal.requireTenantId(), principal.userId(), idempotencyKey, toCommand(body));
    }

    private static StockMovementCommand toCommand(StockMovementRequest body) {
        return new StockMovementCommand(body.productId(), body.quantity(), body.reason());
    }
}
