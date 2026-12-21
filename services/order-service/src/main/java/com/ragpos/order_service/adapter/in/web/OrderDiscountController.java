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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Discount on the whole draft order, same permission as a line discount. */
@RestController
@RequestMapping("/api/orders/{orderId}/discount")
class OrderDiscountController {

    private final AuthProfileClient auth;
    private final EditDraftOrder edit;

    OrderDiscountController(AuthProfileClient auth, EditDraftOrder edit) {
        this.auth = auth;
        this.edit = edit;
    }

    /** Body {@code {"type":"AMOUNT"|"PERCENT","value":number}}. */
    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void set(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
             @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
             @PathVariable UUID orderId, @RequestBody SetOrderDiscount request) {
        var actor = authenticateManager(authorization, cookie);
        edit.setOrderDiscount(actor.tenantId(), actor.userId(), orderId, request.type(), request.value());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void clear(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
               @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
               @PathVariable UUID orderId) {
        var actor = authenticateManager(authorization, cookie);
        edit.clearOrderDiscount(actor.tenantId(), actor.userId(), orderId);
    }

    private AuthProfileClient.Profile authenticateManager(String authorization, String cookie) {
        var actor = auth.authenticate(authorization, cookie);
        if (!actor.allows("sales.discount.manage")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing discount management permission");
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

    record SetOrderDiscount(String type, BigDecimal value) {
    }
}
