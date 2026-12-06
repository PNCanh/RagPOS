package com.ragpos.inventory_service.adapter.out.client;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.ApiErrorResponse;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.port.out.SalesPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
public class SalesClient implements SalesPort {

    private final RestClient orderRestClient;

    public SalesClient(RestClient orderRestClient) {
        this.orderRestClient = orderRestClient;
    }

    @Override
    public Optional<OrderPaymentState> paymentState(UUID tenantId, UUID orderId) {
        try {
            return Optional.ofNullable(orderRestClient.get()
                    .uri("/internal/orders/{orderId}/payment-state", orderId)
                    .headers(h -> tenantHeaders(h, tenantId, null))
                    .retrieve()
                    .body(OrderPaymentState.class));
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
    public Optional<ReturnSnapshot> findReturn(UUID tenantId, UUID returnId) {
        try {
            return Optional.ofNullable(orderRestClient.get()
                    .uri("/internal/returns/{returnId}", returnId)
                    .headers(h -> tenantHeaders(h, tenantId, null))
                    .retrieve()
                    .body(ReturnSnapshot.class));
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
    public void reportStockReceived(UUID tenantId, UUID actorUserId, UUID returnId, List<ReceivedLine> lines, UUID stockOperationId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", lines);
        if (stockOperationId != null) {
            body.put("stockOperationId", stockOperationId);
        }
        try {
            orderRestClient.post()
                    .uri("/internal/returns/{returnId}/stock-received", returnId)
                    .headers(h -> tenantHeaders(h, tenantId, actorUserId))
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (HttpStatusCodeException ex) {
            throw translate(ex);
        } catch (ResourceAccessException ex) {
            throw unavailable(0);
        }
    }

    /** Sales' 4xx answers keep their code and message so the warehouse sees why the receipt was refused. */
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
        return DomainException.serviceUnavailable("SALES_UNAVAILABLE",
                status == 0 ? "Dịch vụ bán hàng không phản hồi." : "Dịch vụ bán hàng trả lỗi " + status + ".");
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
