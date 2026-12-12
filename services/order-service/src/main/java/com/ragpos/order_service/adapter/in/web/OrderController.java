package com.ragpos.order_service.adapter.in.web;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.ragpos.order_service.adapter.out.client.AuthProfileClient;
import com.ragpos.order_service.application.command.CreateDraftOrder;
import com.ragpos.order_service.application.query.FindOrder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/orders")
class OrderController {

    private final AuthProfileClient auth;
    private final CreateDraftOrder createDraftOrder;
    private final FindOrder findOrder;

    OrderController(AuthProfileClient auth, CreateDraftOrder createDraftOrder, FindOrder findOrder) {
        this.auth = auth;
        this.createDraftOrder = createDraftOrder;
        this.findOrder = findOrder;
    }

    @PostMapping
    ResponseEntity<CreateDraftOrder.Result> create(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(name = "Idempotency-Key", required = false) String requestKey) {
        var actor = auth.authenticate(authorization);
        if (!actor.allows("sales.order.create")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing order creation permission");
        }
        try {
            var result = createDraftOrder.execute(actor.tenantId(), actor.userId(), requestKey);
            return ResponseEntity.created(URI.create("/api/orders/" + result.orderId())).body(result);
        } catch (CreateDraftOrder.RequestConflict exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, exception.getMessage());
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage());
        }
    }

    @GetMapping("/{orderId}")
    FindOrder.Result find(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable UUID orderId) {
        var actor = auth.authenticate(authorization);
        return findOrder.execute(actor.tenantId(), actor.userId(), canReadAll(actor), orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
    }

    @GetMapping("/{orderId}/history")
    List<FindOrder.HistoryEntry> history(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable UUID orderId) {
        var actor = auth.authenticate(authorization);
        return findOrder.history(actor.tenantId(), actor.userId(), canReadAll(actor), orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
    }

    @GetMapping("/{orderId}/receipt")
    FindOrder.Receipt receipt(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable UUID orderId) {
        var actor = auth.authenticate(authorization);
        return findOrder.receipt(actor.tenantId(), actor.userId(), canReadAll(actor), orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Receipt not found"));
    }

    private boolean canReadAll(AuthProfileClient.Profile actor) {
        boolean canReadAll = actor.allows("sales.order.read.all");
        if (!canReadAll && !actor.allows("sales.order.read.own")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing order read permission");
        }
        return canReadAll;
    }
}
