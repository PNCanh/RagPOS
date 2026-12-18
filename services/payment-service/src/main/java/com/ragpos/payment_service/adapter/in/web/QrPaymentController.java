package com.ragpos.payment_service.adapter.in.web;

import java.util.List;
import java.util.UUID;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.payment_service.application.command.QrPayments;
import com.ragpos.payment_service.application.query.PaymentView;
import com.ragpos.payment_service.application.query.WebhookResult;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
class QrPaymentController {

    private final QrPayments payments;

    QrPaymentController(QrPayments payments) {
        this.payments = payments;
    }

    @GetMapping("/{paymentId}")
    @RequirePermission({"sales.order.create", "sales.order.read.all", "sales.order.read.own"})
    PaymentView get(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return payments.get(principal.requireTenantId(), paymentId);
    }

    @GetMapping
    @RequirePermission({"sales.order.create", "sales.order.read.all", "sales.order.read.own"})
    List<PaymentView> byOrder(AuthenticatedPrincipal principal, @RequestParam UUID orderId) {
        return payments.byOrder(principal.requireTenantId(), orderId);
    }

    /** Demo helper: the customer paid. 404 MOCK_DISABLED unless PAYMENT_MOCK_ENABLED=true. */
    @PostMapping("/{paymentId}/mock/confirm")
    @RequirePermission("sales.order.create")
    PaymentView mockConfirm(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return payments.simulate(principal.requireTenantId(), paymentId, true);
    }

    /** Demo helper: the bank declined. 404 MOCK_DISABLED unless PAYMENT_MOCK_ENABLED=true. */
    @PostMapping("/{paymentId}/mock/fail")
    @RequirePermission("sales.order.create")
    PaymentView mockFail(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return payments.simulate(principal.requireTenantId(), paymentId, false);
    }

    /** Provider callback: public path, authenticated by the HMAC-SHA256 {@code X-Signature} of the raw body. */
    @PostMapping("/webhooks/{provider}")
    @SecurityRequirements
    ResponseEntity<WebhookResult> webhook(@PathVariable String provider, @RequestBody String rawBody,
                                          @RequestHeader(value = "X-Signature", required = false) String signature) {
        WebhookResult result = payments.handleWebhook(provider, rawBody, signature);
        return ResponseEntity.status(result.httpStatus()).body(result);
    }
}
