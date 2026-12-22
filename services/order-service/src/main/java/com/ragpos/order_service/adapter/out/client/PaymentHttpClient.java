package com.ragpos.order_service.adapter.out.client;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.order_service.application.command.ManageOrderLifecycle.CashPayment;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Payment;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.PaymentPending;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import com.ragpos.order_service.application.command.VerifyAndCloseUnpaid.Outcome;
import com.ragpos.order_service.application.command.VerifyAndCloseUnpaid.Result;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
@ConditionalOnProperty(name = {"PAYMENT_SERVICE_URL", "PAYMENT_INTERNAL_TOKEN"})
public class PaymentHttpClient implements Payment {

    private final RestClient client;

    public PaymentHttpClient(@Value("${PAYMENT_SERVICE_URL}") String url,
                             @Value("${PAYMENT_INTERNAL_TOKEN}") String token) {
        if (!token.matches("[A-Za-z0-9_-]{32,}")) {
            throw new IllegalArgumentException("Payment internal token is missing or invalid");
        }
        var http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = RestClient.builder().baseUrl(url).requestFactory(factory)
                .defaultHeaders(headers -> headers.setBearerAuth(token)).build();
    }

    @Override
    public boolean closeUnpaidOrder(UUID tenantId, UUID orderId, UUID actorId) {
        try {
            var response = post("/internal/payments/close-unpaid", new Close(tenantId, orderId, actorId))
                    .retrieve().toBodilessEntity();
            if (response.getStatusCode().value() != 204) {
                throw unavailable();
            }
            return true;
        } catch (RestClientResponseException exception) {
            if ("PAYMENT_NOT_CLOSABLE".equals(conflictCode(exception))) {
                return false;
            }
            throw unavailable();
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    @Override
    public Optional<CashPayment> lookupCash(UUID tenantId, UUID orderId, UUID operationId) {
        return receipt(client.get().uri("/internal/payments/cash/{tenant}/{order}/{operation}",
                tenantId, orderId, operationId));
    }

    @Override
    public Result verifyAndCloseUnpaid(UUID tenantId, UUID orderId) {
        try {
            var response = post("/internal/payments/verify-and-close-unpaid", new VerifyClose(tenantId, orderId))
                    .retrieve().toEntity(Result.class);
            Result result = response.getBody();
            if (response.getStatusCode().value() != 200 || result == null || result.outcome() == null
                    || (result.outcome() == Outcome.PAID && (result.paymentId() == null || result.paidAt() == null))) {
                throw unavailable();
            }
            return result;
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    @Override
    public Optional<CashPayment> collectCash(UUID tenantId, UUID orderId, UUID actorId, UUID reservationId,
                                             UUID operationId, BigDecimal amount, String currency,
                                             BigDecimal cashReceived, String method) {
        return receipt(post("/internal/payments/cash", new Collect(tenantId, actorId, orderId, reservationId,
                operationId, amount, currency, cashReceived, method)));
    }

    private Optional<CashPayment> receipt(RestClient.RequestHeadersSpec<?> request) {
        try {
            var response = request.retrieve().toEntity(Receipt.class);
            Receipt receipt = response.getBody();
            if (response.getStatusCode().value() != 200 || receipt == null
                    || receipt.paymentId() == null || receipt.paidAt() == null) {
                throw unavailable();
            }
            return Optional.of(new CashPayment(receipt.paymentId(), receipt.paidAt()));
        } catch (RestClientResponseException exception) {
            String code = conflictCode(exception);
            if ("PAYMENT_PENDING".equals(code)) {
                throw new PaymentPending();
            }
            if ("CASH_REFUSED".equals(code)) {
                return Optional.empty();
            }
            if ("OPERATION_MISMATCH".equals(code) || "ALREADY_PAID".equals(code)) {
                throw new Conflict("Payment reported a conflict that needs reconciliation");
            }
            throw unavailable();
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    private RestClient.RequestBodySpec post(String path, Object body) {
        return client.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private static String conflictCode(RestClientResponseException exception) {
        if (exception.getStatusCode().value() != 409) {
            return null;
        }
        try {
            Failure failure = exception.getResponseBodyAs(Failure.class);
            return failure == null ? null : failure.code();
        } catch (RuntimeException invalidResponse) {
            return null;
        }
    }

    private static Unavailable unavailable() {
        return new Unavailable("Payment result is unavailable or needs reconciliation");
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
