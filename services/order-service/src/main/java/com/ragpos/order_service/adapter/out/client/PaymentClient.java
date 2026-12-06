package com.ragpos.order_service.adapter.out.client;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.ApiErrorResponse;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.port.out.PaymentPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
public class PaymentClient implements PaymentPort {

    private final RestClient paymentRestClient;

    public PaymentClient(RestClient paymentRestClient) {
        this.paymentRestClient = paymentRestClient;
    }

    @Override
    public Optional<PaymentSnapshot> find(UUID tenantId, UUID actorUserId, UUID paymentId) {
        try {
            return Optional.ofNullable(paymentRestClient.get()
                    .uri("/internal/payments/{id}", paymentId)
                    .headers(h -> tenantHeaders(h, tenantId, actorUserId))
                    .retrieve()
                    .body(PaymentSnapshot.class));
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw unavailable(ex.getStatusCode().value());
        } catch (ResourceAccessException ex) {
            throw unavailable(0);
        }
    }

    @Override
    public Optional<PaymentSnapshot> latestForOrder(UUID tenantId, UUID actorUserId, UUID orderId) {
        try {
            List<PaymentSnapshot> list = paymentRestClient.get()
                    .uri("/internal/payments/by-order/{orderId}", orderId)
                    .headers(h -> tenantHeaders(h, tenantId, actorUserId))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            return list == null || list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
        } catch (HttpStatusCodeException ex) {
            throw unavailable(ex.getStatusCode().value());
        } catch (ResourceAccessException ex) {
            throw unavailable(0);
        }
    }

    @Override
    public PaymentSnapshot create(UUID tenantId, UUID actorUserId, PaymentRequest request, String idempotencyKey) {
        try {
            PaymentSnapshot created = paymentRestClient.post()
                    .uri("/internal/payments")
                    .headers(h -> {
                        tenantHeaders(h, tenantId, actorUserId);
                        h.set("Idempotency-Key", idempotencyKey);
                    })
                    .body(request)
                    .retrieve()
                    .body(PaymentSnapshot.class);
            if (created == null || created.paymentId() == null) {
                throw unavailable(0);
            }
            return created;
        } catch (HttpStatusCodeException ex) {
            throw translate(ex);
        } catch (ResourceAccessException ex) {
            throw unavailable(0);
        }
    }

    @Override
    public RefundSnapshot refund(UUID tenantId, UUID actorUserId, UUID paymentId, RefundRequest request) {
        try {
            RefundSnapshot refund = paymentRestClient.post()
                    .uri("/internal/payments/{id}/refunds", paymentId)
                    .headers(h -> {
                        tenantHeaders(h, tenantId, actorUserId);
                        h.set("Idempotency-Key", "return:" + request.returnId());
                    })
                    .body(request)
                    .retrieve()
                    .body(RefundSnapshot.class);
            if (refund == null || refund.refundId() == null) {
                throw unavailable(0);
            }
            return refund;
        } catch (HttpStatusCodeException ex) {
            throw translate(ex);
        } catch (ResourceAccessException ex) {
            throw unavailable(0);
        }
    }

    @Override
    public void expire(UUID tenantId, UUID actorUserId, UUID paymentId) {
        try {
            paymentRestClient.post()
                    .uri("/internal/payments/{id}/expire", paymentId)
                    .headers(h -> tenantHeaders(h, tenantId, actorUserId))
                    .retrieve()
                    .toBodilessEntity();
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode() == HttpStatus.CONFLICT || ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                return;
            }
            throw translate(ex);
        } catch (ResourceAccessException ex) {
            throw unavailable(0);
        }
    }

    /** Payment's 4xx answers keep their code and message (the cashier must see CASH_INSUFFICIENT as-is). */
    private static DomainException translate(HttpStatusCodeException ex) {
        ApiErrorResponse body = null;
        try {
            body = ex.getResponseBodyAs(ApiErrorResponse.class);
        } catch (RuntimeException ignored) {
            // non-JSON body
        }
        if (ex.getStatusCode().is4xxClientError() && body != null && body.errorCode() != null) {
            HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
            return new DomainException(status == null ? HttpStatus.CONFLICT : status, body.errorCode(), body.message(),
                    body.fieldErrors() == null ? Map.of() : body.fieldErrors());
        }
        return unavailable(ex.getStatusCode().value());
    }

    private static DomainException unavailable(int status) {
        return DomainException.serviceUnavailable("PAYMENT_UNAVAILABLE",
                status == 0 ? "Dịch vụ thanh toán không phản hồi. Vui lòng thử lại." : "Dịch vụ thanh toán trả lỗi " + status + ".");
    }

    private static void tenantHeaders(HttpHeaders headers, UUID tenantId, UUID actorUserId) {
        String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, actorUserId);
        for (int i = 0; i < pairs.length; i += 2) {
            if (!pairs[i + 1].isEmpty()) {
                headers.set(pairs[i], pairs[i + 1]);
            }
        }
    }
}
