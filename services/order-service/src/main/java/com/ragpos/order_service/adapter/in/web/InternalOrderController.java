package com.ragpos.order_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.adapter.in.web.dto.OrderRequests.PaymentResult;
import com.ragpos.order_service.application.port.in.OrderCheckoutUseCase;
import com.ragpos.order_service.application.port.in.OrderLifecycleUseCase;
import com.ragpos.order_service.application.query.OrderView;
import com.ragpos.order_service.application.query.PaymentStateView;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Service-to-service API (X-Internal-Token). */
@RestController
@RequestMapping("/internal/orders")
public class InternalOrderController {

    private final OrderLifecycleUseCase lifecycle;
    private final OrderCheckoutUseCase checkout;

    public InternalOrderController(OrderLifecycleUseCase lifecycle, OrderCheckoutUseCase checkout) {
        this.lifecycle = lifecycle;
        this.checkout = checkout;
    }

    /** Inventory asks before expiring a lapsed hold: release only when no money was collected. */
    @GetMapping("/{orderId}/payment-state")
    public PaymentStateView paymentState(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        return lifecycle.paymentState(principal.requireTenantId(), principal.userId(), orderId);
    }

    /** Payment reports the outcome of a collection; idempotent, Sales re-checks the payment before completing. */
    @PostMapping("/{orderId}/payment-result")
    public OrderView paymentResult(AuthenticatedPrincipal principal, @PathVariable UUID orderId, @Valid @RequestBody PaymentResult body) {
        return checkout.applyPaymentResult(principal.requireTenantId(), orderId, body.paymentId(), body.status());
    }
}
