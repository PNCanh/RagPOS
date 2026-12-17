package com.ragpos.order_service.adapter.in.web;

import java.time.Instant;
import java.util.UUID;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.adapter.out.persistence.OrderFeedQueries;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Service-to-service reads (shared secret X-Internal-Token + X-Tenant-Id, enforced by ragpos-common). */
@RestController
@RequestMapping("/internal/orders")
class InternalOrderFeedController {

    private final OrderFeedQueries queries;

    InternalOrderFeedController(OrderFeedQueries queries) {
        this.queries = queries;
    }

    @GetMapping("/completed")
    OrderFeedQueries.CompletedPage completed(AuthenticatedPrincipal principal,
                                             @RequestParam(required = false) Instant since,
                                             @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "200") int size) {
        principal.requireService("report-service");
        if (page < 0 || size < 1 || size > OrderFeedQueries.MAX_PAGE_SIZE) {
            throw DomainException.badRequest("INVALID_PAGE",
                    "page must be >= 0 and size between 1 and " + OrderFeedQueries.MAX_PAGE_SIZE);
        }
        return queries.completed(principal.requireTenantId(), since == null ? Instant.EPOCH : since, page, size);
    }

    @GetMapping("/{orderId}/payment-state")
    OrderFeedQueries.PaymentState paymentState(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        return queries.paymentState(principal.requireTenantId(), orderId)
                .orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Order not found."));
    }
}
