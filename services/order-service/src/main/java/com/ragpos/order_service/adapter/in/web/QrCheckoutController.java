package com.ragpos.order_service.adapter.in.web;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.order_service.application.command.QrCheckout;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** QR checkout for cashiers. Authenticated by ragpos-common (JWT + remote session check); see include-paths. */
@RestController
@RequestMapping("/api/orders/{orderId}")
class QrCheckoutController {

    private final QrCheckout checkout;

    QrCheckoutController(QrCheckout checkout) {
        this.checkout = checkout;
    }

    @PostMapping("/payments/qr")
    @RequirePermission("sales.order.create")
    ResponseEntity<QrPaymentResponse> create(AuthenticatedPrincipal principal, @PathVariable UUID orderId,
                                             @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        QrCheckout.QrPayment payment = checkout.create(principal.requireTenantId(), principal.userId(), orderId, key);
        return ResponseEntity.status(HttpStatus.CREATED).body(new QrPaymentResponse(orderId, payment.paymentId(),
                payment.qrPayload(), payment.expiresAt(), payment.status(), payment.amount(), payment.currency()));
    }

    @GetMapping("/payment-status")
    @RequirePermission({"sales.order.create", "sales.order.read.own", "sales.order.read.all"})
    QrCheckout.QrStatus status(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        return checkout.status(principal.requireTenantId(), principal.userId(),
                principal.hasPermission("sales.order.read.all"), orderId);
    }

    @PostMapping("/payments/qr/cancel")
    @RequirePermission("sales.order.create")
    QrCheckout.QrStatus cancel(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        return checkout.cancel(principal.requireTenantId(), principal.userId(), orderId,
                principal.hasPermission("sales.order.cancel"));
    }

    record QrPaymentResponse(UUID orderId, UUID paymentId, String qrPayload, Instant expiresAt, String status,
                             BigDecimal amount, String currency) {
    }
}
