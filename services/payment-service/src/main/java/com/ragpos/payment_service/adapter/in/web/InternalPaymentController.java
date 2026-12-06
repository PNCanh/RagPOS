package com.ragpos.payment_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.payment_service.adapter.in.web.dto.PaymentRequests.CreatePayment;
import com.ragpos.payment_service.adapter.in.web.dto.PaymentRequests.CreateRefund;
import com.ragpos.payment_service.application.query.PageResult;
import com.ragpos.payment_service.application.query.PaymentView;
import com.ragpos.payment_service.application.query.RefundView;
import com.ragpos.payment_service.application.service.PaymentService;
import com.ragpos.payment_service.application.service.RefundService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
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

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Service-to-service API (X-Internal-Token): Sales creates/expires/refunds, Report reconciles. */
@RestController
@RequestMapping("/internal")
public class InternalPaymentController {

    private final PaymentService paymentService;
    private final RefundService refundService;

    public InternalPaymentController(PaymentService paymentService, RefundService refundService) {
        this.paymentService = paymentService;
        this.refundService = refundService;
    }

    @PostMapping("/payments")
    public ResponseEntity<PaymentView> create(AuthenticatedPrincipal principal, @Valid @RequestBody CreatePayment body,
                                              @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        PaymentView view = paymentService.create(principal.requireTenantId(), principal.userId(), body, idempotencyKey, principal.sourceService());
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping("/payments/{paymentId}")
    public PaymentView get(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return paymentService.get(principal.requireTenantId(), paymentId);
    }

    @GetMapping("/payments/by-order/{orderId}")
    public List<PaymentView> byOrder(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        return paymentService.byOrder(principal.requireTenantId(), orderId);
    }

    @PostMapping("/payments/{paymentId}/expire")
    public PaymentView expire(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return paymentService.expire(principal.requireTenantId(), paymentId);
    }

    @PostMapping("/payments/{paymentId}/refunds")
    public ResponseEntity<RefundView> refund(AuthenticatedPrincipal principal, @PathVariable UUID paymentId,
                                             @Valid @RequestBody CreateRefund body,
                                             @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        RefundView view = refundService.create(principal.requireTenantId(), principal.userId(), paymentId, body, idempotencyKey, principal.sourceService());
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping("/payments/{paymentId}/refunds")
    public List<RefundView> refunds(AuthenticatedPrincipal principal, @PathVariable UUID paymentId) {
        return refundService.byPayment(principal.requireTenantId(), paymentId);
    }

    /** Cross-tenant feed for Report reconciliation (tenant comes in each row). */
    @GetMapping("/refunds/succeeded")
    public PageResult<RefundView> succeeded(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant since,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "100") int size) {
        return refundService.succeededSince(since, page, size);
    }
}
