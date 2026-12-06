package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.inventory_service.adapter.in.web.dto.StockCountRequest;
import com.ragpos.inventory_service.application.port.in.StockCountUseCase;
import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.StockCountView;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** FR-INV04: physical counts. A count records the difference against S; it changes nothing until an adjustment is approved. */
@RestController
@RequestMapping("/api/inventory/counts")
public class StockCountController {

    private final StockCountUseCase counts;

    public StockCountController(StockCountUseCase counts) {
        this.counts = counts;
    }

    @PostMapping
    @RequirePermission("inventory.count")
    public ResponseEntity<StockCountView> count(AuthenticatedPrincipal principal, @Valid @RequestBody StockCountRequest body) {
        StockCountView view = counts.count(principal.requireTenantId(), principal.userId(), body.productId(), body.countedQuantity(), body.note());
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping
    @RequirePermission("inventory.read")
    public PageResult<StockCountView> list(AuthenticatedPrincipal principal,
                                           @RequestParam(required = false) UUID productId,
                                           @RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        return counts.list(principal.requireTenantId(), productId, page, size);
    }
}
