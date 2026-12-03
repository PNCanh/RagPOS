package com.ragpos.payment_service.adapter.out.client;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.payment_service.application.port.out.SalesPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.UUID;

/**
 * Runs off the request thread: Sales may be holding the order row while it waits for our answer (cash checkout), so a
 * synchronous callback would block until that request times out.
 */
@Component
public class SalesClient implements SalesPort {

    private static final Logger log = LoggerFactory.getLogger(SalesClient.class);

    private final RestClient orderRestClient;

    public SalesClient(RestClient orderRestClient) {
        this.orderRestClient = orderRestClient;
    }

    @Override
    @Async
    public void notifyResult(UUID tenantId, UUID orderId, UUID paymentId, String status) {
        try {
            orderRestClient.post()
                    .uri("/internal/orders/{orderId}/payment-result", orderId)
                    .headers(h -> {
                        String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, null);
                        for (int i = 0; i < pairs.length; i += 2) {
                            if (!pairs[i + 1].isEmpty()) {
                                h.set(pairs[i], pairs[i + 1]);
                            }
                        }
                    })
                    .body(Map.of("paymentId", paymentId, "status", status))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException ex) {
            log.warn("Sales not told that payment {} of order {} is {}: {}", paymentId, orderId, status, ex.getMessage());
        }
    }
}
