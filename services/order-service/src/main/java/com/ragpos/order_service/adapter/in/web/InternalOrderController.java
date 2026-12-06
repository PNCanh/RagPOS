package com.ragpos.order_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.adapter.in.web.dto.OrderRequests.PaymentResult;
import com.ragpos.order_service.application.port.in.OrderCheckoutUseCase;
import com.ragpos.order_service.application.port.in.OrderHistoryUseCase;
import com.ragpos.order_service.application.port.in.OrderLifecycleUseCase;
import com.ragpos.order_service.application.query.CompletedOrderView;
import com.ragpos.order_service.application.query.OrderView;
import com.ragpos.order_service.application.query.PageResult;
import com.ragpos.order_service.application.query.PaymentStateView;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/** Service-to-service API (X-Internal-Token). */
@RestController
@RequestMapping("/internal/orders")
public class InternalOrderController {

    private final OrderLifecycleUseCase lifecycle;
    private final OrderCheckoutUseCase checkout;
    private final OrderHistoryUseCase history;

    public InternalOrderController(OrderLifecycleUseCase lifecycle, OrderCheckoutUseCase checkout, OrderHistoryUseCase history) {
        this.lifecycle = lifecycle;
        this.checkout = checkout;
        this.history = history;
    }

    /** Report reconciliation: completed sales since a point in time, oldest first; X-Tenant-Id narrows to one tenant. */
    @GetMapping("/completed")
    public PageResult<CompletedOrderView> completed(AuthenticatedPrincipal principal,
                                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant since,
                                                    @RequestParam(defaultValue = "0") int page,
                                                    @RequestParam(defaultValue = "100") int size) {
        return history.completedSince(principal.tenantId(), since, page, size);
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
