package com.ragpos.order_service.adapter.in.web;

import java.math.BigDecimal;
import java.util.UUID;

import com.ragpos.order_service.adapter.out.client.AuthProfileClient;
import com.ragpos.order_service.application.command.EditDraftOrder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/orders/{orderId}/items")
class OrderItemsController {

    private final AuthProfileClient auth;
    private final EditDraftOrder edit;

    OrderItemsController(AuthProfileClient auth, EditDraftOrder edit) {
        this.auth = auth;
        this.edit = edit;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void add(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
             @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
             @PathVariable UUID orderId, @RequestBody AddItem request) {
        var actor = authenticateEditor(authorization, cookie);
        if (request.productId() == null) {
            throw new EditDraftOrder.InvalidItem("Product ID is required");
        }
        edit.add(actor.tenantId(), actor.userId(), orderId, request.productId(), request.quantity());
    }

    @PatchMapping("/{productId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changeQuantity(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                        @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
                        @PathVariable UUID orderId, @PathVariable UUID productId, @RequestBody ChangeQuantity request) {
        var actor = authenticateEditor(authorization, cookie);
        edit.changeQuantity(actor.tenantId(), actor.userId(), orderId, productId, request.quantity());
    }

    @DeleteMapping("/{productId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
                @PathVariable UUID orderId, @PathVariable UUID productId) {
        var actor = authenticateEditor(authorization, cookie);
        edit.remove(actor.tenantId(), actor.userId(), orderId, productId);
    }

    @PutMapping("/{productId}/discount")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setDiscount(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                     @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
                     @PathVariable UUID orderId, @PathVariable UUID productId, @RequestBody SetDiscount request) {
        var actor = auth.authenticate(authorization, cookie);
        if (!actor.allows("sales.discount.manage")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing discount management permission");
        }
        edit.setDiscount(actor.tenantId(), actor.userId(), orderId, productId, request.amount());
    }

    private AuthProfileClient.Profile authenticateEditor(String authorization, String cookie) {
        var actor = auth.authenticate(authorization, cookie);
        if (!actor.allows("sales.order.create")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing order editing permission");
        }
        return actor;
    }

    @ExceptionHandler
    ProblemDetail invalidInput(EditDraftOrder.InvalidItem exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler
    ProblemDetail notFound(EditDraftOrder.NotFound exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler
    ProblemDetail conflict(EditDraftOrder.Conflict exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler
    ProblemDetail catalogUnavailable(EditDraftOrder.CatalogUnavailable exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Product catalog is unavailable");
    }

    record AddItem(UUID productId, BigDecimal quantity) {
    }

    record ChangeQuantity(BigDecimal quantity) {
    }

    record SetDiscount(BigDecimal amount) {
    }
}
