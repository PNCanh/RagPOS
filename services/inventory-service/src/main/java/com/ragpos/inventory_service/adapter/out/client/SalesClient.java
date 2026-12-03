package com.ragpos.inventory_service.adapter.out.client;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.port.out.SalesPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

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
                    .headers(h -> tenantHeaders(h, tenantId))
                    .retrieve()
                    .body(OrderPaymentState.class));
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw DomainException.serviceUnavailable("SALES_UNAVAILABLE", "Dịch vụ bán hàng trả lỗi " + ex.getStatusCode().value() + ".");
        } catch (ResourceAccessException ex) {
            throw DomainException.serviceUnavailable("SALES_UNAVAILABLE", "Dịch vụ bán hàng không phản hồi.");
        }
    }

    private static void tenantHeaders(HttpHeaders headers, UUID tenantId) {
        String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, null);
        for (int i = 0; i < pairs.length; i += 2) {
            if (!pairs[i + 1].isEmpty()) {
                headers.set(pairs[i], pairs[i + 1]);
            }
        }
    }
}
