package com.ragpos.order_service.adapter.in.web;

import java.util.UUID;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.LinkOrderCustomer;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated by ragpos-common (JWT + remote session check); see include-paths in application.yaml. */
@RestController
@RequestMapping("/api/orders/{orderId}/customer")
class OrderCustomerController {

    private final LinkOrderCustomer linkCustomer;

    OrderCustomerController(LinkOrderCustomer linkCustomer) {
        this.linkCustomer = linkCustomer;
    }

    @PutMapping
    @RequirePermission("sales.order.create")
    OrderCustomer set(AuthenticatedPrincipal principal, @PathVariable UUID orderId,
                      @RequestBody SetCustomer request) {
        linkCustomer.link(principal.requireTenantId(), principal.userId(), orderId, request.customerId());
        return new OrderCustomer(orderId, request.customerId());
    }

    @GetMapping
    @RequirePermission({"sales.order.read.own", "sales.order.read.all"})
    OrderCustomer get(AuthenticatedPrincipal principal, @PathVariable UUID orderId) {
        boolean readAll = principal.hasPermission("sales.order.read.all");
        UUID customerId = linkCustomer.find(principal.requireTenantId(), principal.userId(), readAll, orderId)
                .orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Order not found."))
                .orElse(null);
        return new OrderCustomer(orderId, customerId);
    }

    record SetCustomer(UUID customerId) {
    }

    record OrderCustomer(UUID orderId, UUID customerId) {
    }
}
