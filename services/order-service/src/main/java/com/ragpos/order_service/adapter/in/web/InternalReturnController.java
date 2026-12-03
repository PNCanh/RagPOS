package com.ragpos.order_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.adapter.in.web.dto.ReturnRequests.RefundResult;
import com.ragpos.order_service.adapter.in.web.dto.ReturnRequests.StockReceived;
import com.ragpos.order_service.application.port.in.ReturnUseCase;
import com.ragpos.order_service.application.port.in.ReturnUseCase.ReceivedLine;
import com.ragpos.order_service.application.query.ReturnView;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Service-to-service API (X-Internal-Token) around returns: Inventory reads them, Payment and Inventory settle them. */
@RestController
@RequestMapping("/internal/returns")
public class InternalReturnController {

    private final ReturnUseCase returns;

    public InternalReturnController(ReturnUseCase returns) {
        this.returns = returns;
    }

    /** Inventory: what may come back (approved minus received per line) and the SALE_OUT operation it belongs to. */
    @GetMapping("/{returnId}")
    public ReturnView get(AuthenticatedPrincipal principal, @PathVariable UUID returnId) {
        return returns.get(principal.requireTenantId(), returnId);
    }

    /** Payment: the refund for this return ended; idempotent. */
    @PostMapping("/{returnId}/refund-result")
    public ReturnView refundResult(AuthenticatedPrincipal principal, @PathVariable UUID returnId, @Valid @RequestBody RefundResult body) {
        return returns.applyRefundResult(principal.requireTenantId(), returnId, body.refundId(), body.status());
    }

    /** Inventory: quantities received back so far per return line (cumulative); idempotent. */
    @PostMapping("/{returnId}/stock-received")
    public ReturnView stockReceived(AuthenticatedPrincipal principal, @PathVariable UUID returnId, @Valid @RequestBody StockReceived body) {
        return returns.applyStockReceived(principal.requireTenantId(), returnId,
                body.items().stream().map(l -> new ReceivedLine(l.returnItemId(), l.receivedQuantity())).toList(), body.stockOperationId());
    }
}
