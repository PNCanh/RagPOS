package com.ragpos.order_service.adapter.out.client;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.ApiErrorResponse;
import com.ragpos.order_service.application.command.ManageReturns;
import com.ragpos.order_service.application.command.ManageReturns.RefundOutcome;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * {@code POST payment /internal/refunds} with the shared secret (ragpos-common), {@code X-Tenant-Id},
 * {@code X-Actor-User-Id} (the approver, so retries hash the same) and {@code Idempotency-Key: return:{returnId}}.
 * Payment's 400/404/409/422 with an errorCode is a definitive refusal; anything else (5xx, 401/403, timeout,
 * unreadable body) leaves the refund PENDING for a retry.
 */
@Component
@ConditionalOnExpression("!'${order.returns.payment-url:${PAYMENT_SERVICE_URL:}}'.isBlank()")
public class RefundHttpClient implements ManageReturns.Refunds {

    private static final Set<Integer> DEFINITIVE = Set.of(400, 404, 409, 422);
    private static final Set<String> KNOWN_STATUSES = Set.of("SUCCEEDED", "FAILED", "PENDING");

    private final RestClient client;

    public RefundHttpClient(InternalRestClientFactory factory,
                            @Value("${order.returns.payment-url:${PAYMENT_SERVICE_URL:}}") String url) {
        this.client = factory.forBaseUrl(url);
    }

    @Override
    public RefundOutcome refund(ManageReturns.RefundCall call) {
        try {
            Response response = client.post().uri("/internal/refunds")
                    .headers(h -> {
                        String[] pair = InternalRestClientFactory.tenantHeaders(call.tenantId(), call.actorId());
                        h.set(pair[0], pair[1]);
                        h.set(pair[2], pair[3]);
                        h.set("Idempotency-Key", "return:" + call.returnId());
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new Body(call.paymentId(), call.orderId(), call.returnId(), call.amount(), call.currency(),
                            call.reason(), call.items().stream().map(i -> new Item(i.orderItemId(), i.returnItemId(),
                                    i.productId(), i.returnedQuantity(), i.allocatedAmount())).toList(),
                            call.refundMethod()))
                    .retrieve().body(Response.class);
            if (response == null || response.refundId() == null || response.status() == null) {
                return RefundOutcome.unavailable("PAYMENT_BAD_RESPONSE");
            }
            String status = response.status().trim().toUpperCase();
            return RefundOutcome.accepted(response.refundId(), KNOWN_STATUSES.contains(status) ? status : "PENDING");
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            String code = errorCode(exception);
            if (DEFINITIVE.contains(status) && code != null) {
                return RefundOutcome.rejected(code);
            }
            return RefundOutcome.unavailable("PAYMENT_HTTP_" + status);
        } catch (RestClientException exception) {
            return RefundOutcome.unavailable("PAYMENT_UNAVAILABLE");
        }
    }

    private static String errorCode(RestClientResponseException exception) {
        try {
            ApiErrorResponse body = exception.getResponseBodyAs(ApiErrorResponse.class);
            return body == null ? null : body.errorCode();
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    record Body(UUID paymentId, UUID orderId, UUID returnId, BigDecimal amount, String currency, String reason,
                List<Item> items, String refundMethod) {
    }

    record Item(UUID orderItemId, UUID returnItemId, UUID productId, BigDecimal returnedQuantity,
                BigDecimal allocatedAmount) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Response(UUID refundId, String status) {
    }
}
