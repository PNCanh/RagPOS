package com.ragpos.payment_service.adapter.in.web;

import java.math.BigDecimal;
import java.util.UUID;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.payment_service.application.command.QrPayments;
import com.ragpos.payment_service.application.query.PaymentView;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service QR API for Sales. Protected by the ragpos-common shared secret ({@code X-Internal-Token});
 * the tenant comes from {@code X-Tenant-Id}.
 */
@RestController
@RequestMapping("/internal/qr-payments")
class InternalQrPaymentController {

    private final QrPayments payments;

    InternalQrPaymentController(QrPayments payments) {
        this.payments = payments;
    }

    @PostMapping
    ResponseEntity<PaymentView> create(AuthenticatedPrincipal principal, @RequestBody CreateQr body,
                                       @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        UUID actor = body.actorId() != null ? body.actorId() : principal.userId();
        PaymentView view = payments.create(principal.requireTenantId(), actor, body.orderId(), body.reservationId(),
                body.amount(), body.currency(), idempotencyKey, principal.sourceService());
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping("/{paymentId}")
    PaymentView get(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return payments.get(principal.requireTenantId(), paymentId);
    }

    @PostMapping("/{paymentId}/expire")
    PaymentView expire(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return payments.expire(principal.requireTenantId(), paymentId);
    }

    record CreateQr(UUID orderId, UUID reservationId, BigDecimal amount, String currency, UUID actorId) {
    }
}
