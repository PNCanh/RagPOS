package com.ragpos.order_service.adapter.in.web;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.order_service.application.command.ManageReturns;
import com.ragpos.order_service.application.query.ReturnView;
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

/** Returns at the counter (FR-POS11). Authenticated by ragpos-common: include-paths /api/returns, /api/returns/**. */
@RestController
@RequestMapping("/api/returns")
class ReturnController {

    private final ManageReturns returns;

    ReturnController(ManageReturns returns) {
        this.returns = returns;
    }

    @PostMapping
    @RequirePermission("sales.return.create")
    ResponseEntity<ReturnView> create(AuthenticatedPrincipal principal,
                                      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                      @RequestBody CreateReturn body) {
        ReturnView view = returns.create(principal.requireTenantId(), principal.userId(), idempotencyKey,
                body.orderId(), body.reason(), lines(body.lines()), body.refundMethod());
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping
    @RequirePermission({"sales.return.create", "sales.return.approve", "inventory.return.receive"})
    ReturnView.Page list(AuthenticatedPrincipal principal, @RequestParam(required = false) UUID orderId,
                         @RequestParam(required = false) String status, @RequestParam(required = false) Integer page,
                         @RequestParam(required = false) Integer size) {
        return returns.list(principal.requireTenantId(), orderId, status, page, size);
    }

    @GetMapping("/{returnId}")
    @RequirePermission({"sales.return.create", "sales.return.approve", "inventory.return.receive"})
    ReturnView get(AuthenticatedPrincipal principal, @PathVariable UUID returnId) {
        return returns.get(principal.requireTenantId(), returnId);
    }

    @PostMapping("/{returnId}/approve")
    @RequirePermission("sales.return.approve")
    ReturnView approve(AuthenticatedPrincipal principal, @PathVariable UUID returnId,
                       @RequestBody(required = false) ApproveReturn body) {
        return returns.approve(principal.requireTenantId(), principal.userId(), returnId,
                body == null ? List.of() : lines(body.lines()), body == null ? null : body.note());
    }

    @PostMapping("/{returnId}/reject")
    @RequirePermission("sales.return.approve")
    ReturnView reject(AuthenticatedPrincipal principal, @PathVariable UUID returnId,
                      @RequestBody(required = false) RejectReturn body) {
        return returns.reject(principal.requireTenantId(), principal.userId(), returnId,
                body == null ? null : body.reason());
    }

    /** Re-sends a refund left PENDING (payment unreachable) or FAILED; no-op once SUCCEEDED. */
    @PostMapping("/{returnId}/refund/retry")
    @RequirePermission("sales.return.approve")
    ReturnView retryRefund(AuthenticatedPrincipal principal, @PathVariable UUID returnId) {
        return returns.retryRefund(principal.requireTenantId(), returnId);
    }

    private static List<ManageReturns.Line> lines(List<LineBody> lines) {
        return lines == null ? List.of() : lines.stream()
                .map(line -> line == null ? null : new ManageReturns.Line(line.orderItemId(), line.quantity()))
                .toList();
    }

    record LineBody(UUID orderItemId, BigDecimal quantity) {
    }

    /** {@code refundMethod} CASH (default) or TRANSFER: how the money goes back to the customer. */
    record CreateReturn(UUID orderId, String reason, @JsonAlias("items") List<LineBody> lines, String refundMethod) {
    }

    /** Omit lines to approve exactly what was requested. */
    record ApproveReturn(@JsonAlias("items") List<LineBody> lines, String note) {
    }

    record RejectReturn(String reason) {
    }
}
