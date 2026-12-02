package com.ragpos.order_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.application.port.in.OrderLifecycleUseCase;
import com.ragpos.order_service.application.query.PaymentStateView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Service-to-service API (X-Internal-Token). */
@RestController
@RequestMapping("/internal/orders")
public class InternalOrderController {

    private final OrderLifecycleUseCase lifecycle;

    public InternalOrderController(OrderLifecycleUseCase lifecycle) {
        this.lifecycle = lifecycle;
    }

    /** Inventory asks before expiring a lapsed hold: release only when no money was collected. */
    @GetMapping("/{orderId}/payment-state")
    public PaymentStateView paymentState(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        return lifecycle.paymentState(principal.requireTenantId(), principal.userId(), orderId);
    }
}
