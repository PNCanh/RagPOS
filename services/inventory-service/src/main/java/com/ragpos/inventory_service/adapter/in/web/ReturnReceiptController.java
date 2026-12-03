package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.inventory_service.adapter.in.web.dto.ReturnReceiptRequests.Create;
import com.ragpos.inventory_service.application.port.in.ReturnReceiptUseCase;
import com.ragpos.inventory_service.application.port.in.ReturnReceiptUseCase.ReceiptLine;
import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.ReturnReceiptView;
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

/** FR-INV10: the warehouse receives goods of an approved return (draft, then confirm). */
@RestController
@RequestMapping("/api/inventory/return-receipts")
@RequirePermission("inventory.return.receive")
public class ReturnReceiptController {

    private final ReturnReceiptUseCase receipts;

    public ReturnReceiptController(ReturnReceiptUseCase receipts) {
        this.receipts = receipts;
    }

    @PostMapping
    public ResponseEntity<ReturnReceiptView> create(AuthenticatedPrincipal principal, @Valid @RequestBody Create body) {
        ReturnReceiptView view = receipts.create(principal.requireTenantId(), principal.userId(), body.returnId(), body.note(),
                body.items().stream().map(l -> new ReceiptLine(l.returnItemId(), l.sellableQuantity(), l.damagedQuantity(), l.conditionNote())).toList());
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @PostMapping("/{receiptId}/confirm")
    public ReturnReceiptView confirm(AuthenticatedPrincipal principal, @PathVariable UUID receiptId) {
        return receipts.confirm(principal.requireTenantId(), principal.userId(), receiptId);
    }

    @GetMapping
    public PageResult<ReturnReceiptView> list(AuthenticatedPrincipal principal,
                                              @RequestParam(required = false) UUID returnId,
                                              @RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "20") int size) {
        return receipts.list(principal.requireTenantId(), returnId, page, size);
    }

    @GetMapping("/{receiptId}")
    public ReturnReceiptView get(AuthenticatedPrincipal principal, @PathVariable UUID receiptId) {
        return receipts.get(principal.requireTenantId(), receiptId);
    }
}
