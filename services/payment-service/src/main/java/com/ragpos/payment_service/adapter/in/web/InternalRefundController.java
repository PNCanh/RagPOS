package com.ragpos.payment_service.adapter.in.web;

import java.time.Instant;
import java.util.UUID;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.payment_service.application.command.Refunds;
import com.ragpos.payment_service.application.query.RefundView;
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

/**
 * Service-to-service refund API (Sales creates refunds, Report reads the succeeded feed). Protected by the
 * ragpos-common shared secret; the tenant comes from {@code X-Tenant-Id} except for the multi-tenant feed.
 */
@RestController
@RequestMapping("/internal/refunds")
class InternalRefundController {

    private final Refunds refunds;

    InternalRefundController(Refunds refunds) {
        this.refunds = refunds;
    }

    @PostMapping
    ResponseEntity<RefundView> create(AuthenticatedPrincipal principal, @RequestBody Refunds.Request body,
                                      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        RefundView view = refunds.create(principal.requireTenantId(), principal.userId(), body, idempotencyKey,
                principal.sourceService());
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    /** Declared before {@code /{id}} on purpose; literal paths win in Spring MVC. Answers for every tenant. */
    @GetMapping("/succeeded")
    Refunds.Page succeeded(AuthenticatedPrincipal principal, @RequestParam(required = false) Instant since,
                           @RequestParam(required = false) Integer page,
                           @RequestParam(required = false) Integer size) {
        principal.requireService("report-service");
        return refunds.succeededSince(since, page, size);
    }

    @GetMapping("/{refundId}")
    RefundView get(AuthenticatedPrincipal principal, @PathVariable UUID refundId) {
        return refunds.get(principal.requireTenantId(), refundId);
    }
}
