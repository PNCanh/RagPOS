package com.ragpos.order_service.application.command;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Payment;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class VerifyAndCloseUnpaid {

    private final Store store;
    private final ObjectProvider<Payment> payments;

    public VerifyAndCloseUnpaid(Store store, ObjectProvider<Payment> payments) {
        this.store = store;
        this.payments = payments;
    }

    public Result execute(UUID tenantId, UUID orderId, UUID reservationId, String key) {
        if (key == null || key.isBlank() || key.length() > 128 || key.indexOf(0) >= 0) {
            throw DomainException.badRequest("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key must contain 1–128 characters.");
        }
        Request request = new Request(tenantId, orderId, reservationId, key);
        Optional<Result> previous = store.begin(request);
        if (previous.isPresent()) {
            return previous.get();
        }
        Payment payment = payments.getIfAvailable();
        if (payment == null) {
            return Result.unknown();
        }
        Result result;
        try {
            result = payment.verifyAndCloseUnpaid(tenantId, orderId);
        } catch (Unavailable failure) {
            return Result.unknown();
        }
        return result.outcome() == Outcome.UNKNOWN ? result : store.finish(request, result);
    }

    public interface Store {
        Optional<Result> begin(Request request);
        Result finish(Request request, Result result);
    }

    public record Request(UUID tenantId, UUID orderId, UUID reservationId, String key) {
    }

    public enum Outcome { PAID, CLOSED_UNPAID, UNKNOWN }

    public record Result(Outcome outcome, UUID paymentId, Instant paidAt) {
        public static Result unknown() {
            return new Result(Outcome.UNKNOWN, null, null);
        }
    }
}
