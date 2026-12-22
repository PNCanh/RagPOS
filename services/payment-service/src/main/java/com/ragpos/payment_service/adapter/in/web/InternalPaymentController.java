package com.ragpos.payment_service.adapter.in.web;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;

import com.ragpos.payment_service.application.command.CashPayment;
import com.ragpos.payment_service.application.command.CashPayment.Request;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/internal/payments")
class InternalPaymentController {

    private final CashPayment payment;
    private final byte[] expectedAuthorization;

    InternalPaymentController(CashPayment payment, @Value("${PAYMENT_INTERNAL_TOKEN:}") String token) {
        this.payment = payment;
        if (!token.matches("[A-Za-z0-9_-]{32,}")) {
            throw new IllegalArgumentException("Payment internal token is missing or invalid");
        }
        expectedAuthorization = bytes("Bearer " + token);
    }

    @PostMapping("/cash")
    ResponseEntity<?> collect(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth,
                              @RequestBody Collect body) {
        requireService(auth);
        if (body.tenantId() == null || body.actorId() == null || body.orderId() == null
                || body.reservationId() == null || body.operationId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payment identifiers are required");
        }
        Request request;
        try {
            request = new Request(body.tenantId(), body.actorId(), body.orderId(), body.reservationId(),
                    body.operationId(), body.amount(), body.currency(), body.cashReceived(), body.method());
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage());
        }
        return response(payment.collect(request));
    }

    @GetMapping("/cash/{tenantId}/{orderId}/{operationId}")
    ResponseEntity<?> lookup(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth,
                             @PathVariable UUID tenantId, @PathVariable UUID orderId, @PathVariable UUID operationId) {
        requireService(auth);
        return response(payment.lookup(tenantId, orderId, operationId));
    }

    private ResponseEntity<?> response(CashPayment.Result result) {
        return switch (result.outcome()) {
            case UNKNOWN -> ResponseEntity.notFound().build();
            case PAID -> ResponseEntity.ok(new Receipt(result.paymentId(), result.paidAt()));
            case CASH_REFUSED, OPERATION_MISMATCH, ALREADY_PAID, PAYMENT_PENDING ->
                    ResponseEntity.status(HttpStatus.CONFLICT).body(new Failure(result.outcome().name()));
            default -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new Failure("PAYMENT_UNAVAILABLE"));
        };
    }

    @PostMapping("/close-unpaid")
    ResponseEntity<?> close(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth,
                            @RequestBody Close body) {
        requireService(auth);
        if (body.tenantId() == null || body.orderId() == null || body.actorId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payment identifiers are required");
        }
        return payment.closeUnpaid(body.tenantId(), body.orderId(), body.actorId())
                ? ResponseEntity.noContent().build()
                : ResponseEntity.status(HttpStatus.CONFLICT).body(new Failure("PAYMENT_NOT_CLOSABLE"));
    }

    private void requireService(String auth) {
        if (auth == null || !MessageDigest.isEqual(expectedAuthorization, bytes(auth))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Service credentials are required");
        }
    }

    @PostMapping("/verify-and-close-unpaid")
    CashPayment.CloseResult verifyAndCloseUnpaid(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth,
            @RequestBody VerifyClose body) {
        requireService(auth);
        if (body.tenantId() == null || body.orderId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payment identifiers are required");
        }
        return payment.verifyAndCloseUnpaid(body.tenantId(), body.orderId());
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    record Collect(UUID tenantId, UUID actorId, UUID orderId, UUID reservationId, UUID operationId,
                   BigDecimal amount, String currency, BigDecimal cashReceived, String method) {
    }

    record Close(UUID tenantId, UUID orderId, UUID actorId) {
    }

    record VerifyClose(UUID tenantId, UUID orderId) {
    }

    record Receipt(UUID paymentId, Instant paidAt) {
    }

    record Failure(String code) {
    }
}
