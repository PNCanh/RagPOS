package com.ragpos.order_service.adapter.in.web;

import java.math.BigDecimal;
import java.util.UUID;

import com.ragpos.order_service.adapter.out.client.AuthProfileClient;
import com.ragpos.order_service.application.command.CompleteCashOrder;
import com.ragpos.order_service.application.command.ManageOrderLifecycle;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/orders/{orderId}")
class OrderLifecycleController {

    private final AuthProfileClient auth;
    private final ManageOrderLifecycle lifecycle;
    private final CompleteCashOrder cashCheckout;

    OrderLifecycleController(AuthProfileClient auth, ManageOrderLifecycle lifecycle, CompleteCashOrder cashCheckout) {
        this.auth = auth;
        this.lifecycle = lifecycle;
        this.cashCheckout = cashCheckout;
    }

    @PostMapping("/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirm(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                 @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
                 @PathVariable UUID orderId) {
        var actor = authorize(authorization, cookie, "sales.order.create");
        lifecycle.confirm(actor.tenantId(), actor.userId(), orderId);
    }

    @PostMapping("/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
                @PathVariable UUID orderId, @RequestBody CancelOrder request) {
        var actor = authorize(authorization, cookie, "sales.order.cancel");
        lifecycle.cancel(actor.tenantId(), actor.userId(), orderId, request.reason());
    }

    @PostMapping("/revise")
    Revision revise(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                    @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
                    @PathVariable UUID orderId) {
        var actor = authorize(authorization, cookie, "sales.order.create");
        return new Revision(lifecycle.revise(actor.tenantId(), actor.userId(), orderId));
    }

    record Revision(UUID orderId) {}

    @PostMapping("/payments/cash")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void collectCash(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                     @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
                     @RequestHeader(name = "Idempotency-Key", required = false) String requestKey,
                     @PathVariable UUID orderId, @RequestBody(required = false) CashCheckout request) {
        var actor = authorize(authorization, cookie, "sales.order.create");
        cashCheckout.execute(actor.tenantId(), actor.userId(), orderId, requestKey,
                request == null ? null : request.cashReceived());
    }

    @PostMapping("/payments/cash/recover")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void recoverCash(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                     @RequestHeader(name = HttpHeaders.COOKIE, required = false) String cookie,
                     @PathVariable UUID orderId) {
        var actor = authorize(authorization, cookie, "sales.order.create");
        cashCheckout.recover(actor.tenantId(), actor.userId(), orderId);
    }

    private AuthProfileClient.Profile authorize(String authorization, String cookie, String permission) {
        var actor = auth.authenticate(authorization, cookie);
        if (!actor.allows(permission)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing order permission");
        }
        return actor;
    }

    @ExceptionHandler
    ProblemDetail notFound(ManageOrderLifecycle.NotFound exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Order not found");
    }

    @ExceptionHandler
    ProblemDetail conflict(ManageOrderLifecycle.Conflict exception) {
        if (exception instanceof ManageOrderLifecycle.CountLocked locked) {
            ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, locked.getMessage());
            detail.setProperty("errorCode", "PRODUCT_COUNT_IN_PROGRESS");
            detail.setProperty("lineErrors", locked.lines());
            return detail;
        }
        if (exception instanceof ManageOrderLifecycle.PriceChanged changed) {
            ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, changed.getMessage());
            detail.setProperty("errorCode", "PRICE_CHANGED_BEFORE_RESERVE");
            detail.setProperty("lineErrors", changed.lines());
            return detail;
        }
        if (exception instanceof ManageOrderLifecycle.ReservationExpired) {
            ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, exception.getMessage());
            detail.setProperty("errorCode", "RESERVATION_EXPIRED_DURING_VERIFICATION");
            return detail;
        }
        if (exception instanceof ManageOrderLifecycle.PaymentPending) {
            ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                    "Đơn đang chờ thanh toán QR. Hãy hủy QR trước khi thu tiền mặt.");
            detail.setProperty("errorCode", "PAYMENT_PENDING");
            return detail;
        }
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler
    ProblemDetail unavailable(ManageOrderLifecycle.Unavailable exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, exception.getMessage());
    }

    @ExceptionHandler
    ProblemDetail invalidReason(ManageOrderLifecycle.InvalidReason exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "A valid cancellation reason is required");
    }

    @ExceptionHandler
    ProblemDetail invalidKey(CompleteCashOrder.InvalidKey exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "A valid Idempotency-Key is required");
    }

    @ExceptionHandler
    ProblemDetail invalidCash(CompleteCashOrder.InvalidCash exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    record CashCheckout(BigDecimal cashReceived) {
    }

    record CancelOrder(String reason) {
    }
}
