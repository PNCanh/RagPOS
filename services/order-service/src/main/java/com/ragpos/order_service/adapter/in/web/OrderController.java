package com.ragpos.order_service.adapter.in.web;

import java.net.URI;
import java.time.Instant;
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
import org.springframework.web.bind.annotation.RequestParam;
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
            @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
            @RequestHeader(name = "Idempotency-Key", required = false) String requestKey) {
        var actor = auth.authenticate(authorization, cookie);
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

    @GetMapping
    FindOrder.OrderPage list(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
            @RequestParam(required = false) String orderNumber,
            @RequestParam(required = false) FindOrder.OrderStatus status,
            @RequestParam(required = false) Instant createdFrom,
            @RequestParam(required = false) Instant createdTo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        var actor = auth.authenticate(authorization, cookie);
        boolean readAll = canReadAll(actor);
        FindOrder.Filters filters;
        try {
            filters = new FindOrder.Filters(orderNumber, status, createdFrom, createdTo, page, size);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage());
        }
        return findOrder.list(actor.tenantId(), actor.userId(), readAll, filters);
    }

    @GetMapping("/{orderId}")
    FindOrder.Result find(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
            @PathVariable UUID orderId) {
        var actor = auth.authenticate(authorization, cookie);
        return findOrder.execute(actor.tenantId(), actor.userId(), canReadAll(actor), orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
    }

    @GetMapping("/{orderId}/history")
    List<FindOrder.HistoryEntry> history(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
            @PathVariable UUID orderId) {
        var actor = auth.authenticate(authorization, cookie);
        return findOrder.history(actor.tenantId(), actor.userId(), canReadAll(actor), orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
    }

    @GetMapping("/{orderId}/receipt")
    FindOrder.Receipt receipt(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
            @PathVariable UUID orderId) {
        var actor = auth.authenticate(authorization, cookie);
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
