package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.inventory_service.adapter.in.web.dto.AdjustmentRequests.Create;
import com.ragpos.inventory_service.adapter.in.web.dto.AdjustmentRequests.Decision;
import com.ragpos.inventory_service.application.port.in.StockAdjustmentUseCase;
import com.ragpos.inventory_service.application.port.in.StockAdjustmentUseCase.RequestCommand;
import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.StockAdjustmentResult;
import com.ragpos.inventory_service.application.query.StockAdjustmentView;
import com.ragpos.inventory_service.domain.model.AdjustmentStatus;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** FR-INV05: adjustment requests raised by the warehouse (inventory.count) and decided by an approver (inventory.adjust.approve). */
@RestController
@RequestMapping("/api/inventory/adjustments")
public class StockAdjustmentController {

    private final StockAdjustmentUseCase adjustments;

    public StockAdjustmentController(StockAdjustmentUseCase adjustments) {
        this.adjustments = adjustments;
    }

    @PostMapping
    @RequirePermission("inventory.count")
    public ResponseEntity<StockAdjustmentView> request(AuthenticatedPrincipal principal, @Valid @RequestBody Create body) {
        StockAdjustmentView view = adjustments.request(principal.requireTenantId(), principal.userId(),
                new RequestCommand(body.countId(), body.productId(), body.delta(), body.reason(), body.supersedesId()));
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @PostMapping("/{adjustmentId}/approve")
    @RequirePermission("inventory.adjust.approve")
    public StockAdjustmentResult approve(AuthenticatedPrincipal principal, @PathVariable UUID adjustmentId,
                                         @Valid @RequestBody(required = false) Decision body) {
        return adjustments.approve(principal.requireTenantId(), principal.userId(), adjustmentId, body == null ? null : body.note());
    }

    @PostMapping("/{adjustmentId}/reject")
    @RequirePermission("inventory.adjust.approve")
    public StockAdjustmentView reject(AuthenticatedPrincipal principal, @PathVariable UUID adjustmentId,
                                      @Valid @RequestBody(required = false) Decision body) {
        return adjustments.reject(principal.requireTenantId(), principal.userId(), adjustmentId, body == null ? null : body.note());
    }

    @GetMapping
    @RequirePermission("inventory.read")
    public PageResult<StockAdjustmentView> list(AuthenticatedPrincipal principal,
                                                @RequestParam(required = false) AdjustmentStatus status,
                                                @RequestParam(required = false) UUID productId,
                                                @RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        return adjustments.list(principal.requireTenantId(), status, productId, page, size);
    }

    @GetMapping("/{adjustmentId}")
    @RequirePermission("inventory.read")
    public StockAdjustmentView get(AuthenticatedPrincipal principal, @PathVariable UUID adjustmentId) {
        return adjustments.get(principal.requireTenantId(), adjustmentId);
    }
}
