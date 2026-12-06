package com.ragpos.payment_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.payment_service.adapter.in.web.dto.PaymentRequests.CreatePayment;
import com.ragpos.payment_service.application.query.PaymentView;
import com.ragpos.payment_service.application.query.WebhookResult;
import com.ragpos.payment_service.application.service.PaymentService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping
    @RequirePermission("sales.order.create")
    public ResponseEntity<PaymentView> create(AuthenticatedPrincipal principal, @Valid @RequestBody CreatePayment body,
                                              @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        PaymentView view = paymentService.create(principal.requireTenantId(), principal.userId(), body, idempotencyKey, "web");
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping("/{paymentId}")
    @RequirePermission({"sales.order.create", "sales.order.read.all", "sales.order.read.own"})
    public PaymentView get(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return paymentService.get(principal.requireTenantId(), paymentId);
    }

    @GetMapping
    @RequirePermission({"sales.order.create", "sales.order.read.all", "sales.order.read.own"})
    public List<PaymentView> byOrder(AuthenticatedPrincipal principal, @RequestParam UUID orderId) {
        return paymentService.byOrder(principal.requireTenantId(), orderId);
    }

    /** Demo helpers: pretend the customer paid (or the bank declined). Only when PAYMENT_MOCK_ENABLED=true. */
    @PostMapping("/{paymentId}/mock/confirm")
    @RequirePermission("sales.order.create")
    public PaymentView mockConfirm(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return paymentService.simulateProviderResult(principal.requireTenantId(), paymentId, true);
    }

    @PostMapping("/{paymentId}/mock/fail")
    @RequirePermission("sales.order.create")
    public PaymentView mockFail(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return paymentService.simulateProviderResult(principal.requireTenantId(), paymentId, false);
    }

    /** Provider callback: public path, authenticated by the HMAC signature header instead of a session. */
    @PostMapping("/webhooks/{provider}")
    public ResponseEntity<WebhookResult> webhook(@PathVariable String provider, @RequestBody String rawBody,
                                                 @RequestHeader(value = "X-Signature", required = false) String signature) {
        WebhookResult result = paymentService.handleWebhook(provider, rawBody, signature);
        return ResponseEntity.status(result.httpStatus()).body(result);
    }
}
