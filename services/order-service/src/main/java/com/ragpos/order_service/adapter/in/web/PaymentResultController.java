package com.ragpos.order_service.adapter.in.web;

import java.time.Instant;
import java.util.UUID;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.application.command.QrCheckout;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Payment's push of a final QR state (handoff 13 §2.2). Shared secret X-Internal-Token + X-Tenant-Id (ragpos-common).
 * Idempotent: duplicates and out-of-order deliveries never complete an order twice.
 */
@RestController
class PaymentResultController {

    private final QrCheckout checkout;

    PaymentResultController(QrCheckout checkout) {
        this.checkout = checkout;
    }

    @PostMapping("/internal/orders/{orderId}/payment-result")
    PaymentResultResponse paymentResult(AuthenticatedPrincipal principal, @PathVariable UUID orderId,
                                        @RequestBody PaymentResult body) {
        String outcome = checkout.apply(principal.requireTenantId(), orderId, body.paymentId(), body.status(),
                body.paidAt());
        return new PaymentResultResponse(orderId, body.paymentId(), outcome);
    }

    record PaymentResult(UUID paymentId, String status, Instant paidAt) {
    }

    record PaymentResultResponse(UUID orderId, UUID paymentId, String outcome) {
    }
}
