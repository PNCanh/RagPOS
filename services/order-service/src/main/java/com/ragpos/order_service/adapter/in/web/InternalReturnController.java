package com.ragpos.order_service.adapter.in.web;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.application.command.ManageReturns;
import com.ragpos.order_service.application.query.ReturnView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service API around returns (shared secret X-Internal-Token + X-Tenant-Id): Inventory reads a return and
 * reports goods received; Payment (future async providers) reports refund results. Both posts are idempotent.
 */
@RestController
@RequestMapping("/internal/returns/{returnId}")
class InternalReturnController {

    private final ManageReturns returns;

    InternalReturnController(ManageReturns returns) {
        this.returns = returns;
    }

    @GetMapping
    ReturnView get(AuthenticatedPrincipal principal, @PathVariable UUID returnId) {
        return returns.get(principal.requireTenantId(), returnId);
    }

    /** Cumulative received quantity per return line (inventory sends both "items" and "lines"). */
    @PostMapping("/stock-received")
    ReturnView stockReceived(AuthenticatedPrincipal principal, @PathVariable UUID returnId,
                             @RequestBody StockReceived body) {
        List<ReceivedLine> lines = body.items() != null && !body.items().isEmpty() ? body.items() : body.lines();
        return returns.stockReceived(principal.requireTenantId(), returnId, lines == null ? null : lines.stream()
                        .map(l -> l == null ? null : new ManageReturns.Received(l.returnItemId(), l.receivedQuantity()))
                        .toList(),
                body.stockOperationId(), principal.sourceService());
    }

    @PostMapping("/refund-result")
    ReturnView refundResult(AuthenticatedPrincipal principal, @PathVariable UUID returnId,
                            @RequestBody RefundResult body) {
        return returns.refundResult(principal.requireTenantId(), returnId, body.refundId(), body.status(),
                principal.sourceService());
    }

    record ReceivedLine(UUID returnItemId, @JsonAlias("alreadyReceivedQuantity") BigDecimal receivedQuantity) {
    }

    record StockReceived(List<ReceivedLine> items, List<ReceivedLine> lines, UUID stockOperationId) {
    }

    record RefundResult(UUID refundId, String status) {
    }
}
