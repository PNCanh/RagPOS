package com.ragpos.order_service.adapter.out.client;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.QrCheckout;
import com.ragpos.order_service.application.command.QrCheckout.QrPayment;
import com.ragpos.order_service.application.command.QrCheckout.Refused;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Payment's /internal/qr-payments (handoff 13 §2.1), shared secret X-Internal-Token + X-Tenant-Id via ragpos-common.
 * Idempotency-Key of a create is the order's QR_CHECKOUT operation id. 4xx = {@link Refused}; else 503.
 */
@Component
@ConditionalOnExpression("!'${order.qr.payment-url:${PAYMENT_SERVICE_URL:}}'.isBlank()")
public class QrPaymentHttpClient implements QrCheckout.Payments {

    private static final String BASE = "/internal/qr-payments";

    private final RestClient client;

    @Autowired
    public QrPaymentHttpClient(InternalRestClientFactory factory,
                               @Value("${order.qr.payment-url:${PAYMENT_SERVICE_URL:}}") String url) {
        this(factory.forBaseUrl(url));
    }

    QrPaymentHttpClient(RestClient client) {
        this.client = client;
    }

    @Override
    public QrPayment create(UUID tenantId, UUID actorId, UUID orderId, UUID reservationId, BigDecimal amount,
                            String currency, UUID operationId) {
        return call(() -> client.post().uri(BASE)
                .headers(h -> tenant(h, tenantId, actorId))
                .header("Idempotency-Key", operationId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new Create(orderId, reservationId, amount, currency, actorId))
                .retrieve().body(View.class));
    }

    @Override
    public QrPayment get(UUID tenantId, UUID paymentId) {
        return call(() -> client.get().uri(BASE + "/{id}", paymentId)
                .headers(h -> tenant(h, tenantId, null))
                .retrieve().body(View.class));
    }

    @Override
    public QrPayment expire(UUID tenantId, UUID paymentId) {
        return call(() -> client.post().uri(BASE + "/{id}/expire", paymentId)
                .headers(h -> tenant(h, tenantId, null))
                .retrieve().body(View.class));
    }

    private static QrPayment call(java.util.function.Supplier<View> request) {
        View view;
        try {
            view = request.get();
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().is4xxClientError()) {
                throw new Refused(errorCode(exception));
            }
            throw unavailable();
        } catch (RestClientException exception) {
            throw unavailable();
        }
        if (view == null || view.paymentId() == null || view.status() == null) {
            throw unavailable();
        }
        return new QrPayment(view.paymentId(), view.status(), view.qrPayload(), view.expiresAt(), view.paidAt(),
                view.amount(), view.currency());
    }

    private static void tenant(HttpHeaders headers, UUID tenantId, UUID actorId) {
        String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, actorId);
        for (int i = 0; i < pairs.length; i += 2) {
            headers.set(pairs[i], pairs[i + 1]);
        }
    }

    private static String errorCode(RestClientResponseException exception) {
        try {
            Failure failure = exception.getResponseBodyAs(Failure.class);
            return failure == null ? null : failure.errorCode();
        } catch (RuntimeException invalidResponse) {
            return null;
        }
    }

    private static DomainException unavailable() {
        return DomainException.serviceUnavailable("PAYMENT_SERVICE_UNAVAILABLE", "Không liên lạc được Payment.");
    }

    record Create(UUID orderId, UUID reservationId, BigDecimal amount, String currency, UUID actorId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record View(UUID paymentId, String status, String qrPayload, Instant expiresAt, Instant paidAt, BigDecimal amount,
                String currency) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Failure(String errorCode) {
    }
}
