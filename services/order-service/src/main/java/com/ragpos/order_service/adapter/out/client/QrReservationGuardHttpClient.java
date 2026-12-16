package com.ragpos.order_service.adapter.out.client;

import java.util.Map;
import java.util.UUID;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import com.ragpos.order_service.application.command.QrCheckout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Guarantees the order's hold before a QR is opened (handoff 09 §2.4, open issue 3): a guaranteed hold is never
 * expired by Inventory's scheduler, so a QR paid near the hold deadline can still be committed.
 * 200 = true; 409 or 404 = false (hold not ACTIVE / missing); anything else throws.
 */
@Component
@ConditionalOnExpression("!'${order.clients.inventory-url:}'.isBlank()")
public class QrReservationGuardHttpClient implements QrCheckout.ReservationGuard {

    private final RestClient client;

    @Autowired
    public QrReservationGuardHttpClient(InternalRestClientFactory factory,
                                        @Value("${order.clients.inventory-url}") String url) {
        this(factory.forBaseUrl(url));
    }

    QrReservationGuardHttpClient(RestClient client) {
        this.client = client;
    }

    @Override
    public boolean guarantee(UUID tenantId, UUID orderId, UUID reservationId, UUID operationId) {
        try {
            String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, null);
            client.post().uri("/internal/inventory/reservations/{id}/guarantee", reservationId)
                    .headers(h -> h.set(pairs[0], pairs[1]))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("orderId", orderId, "operationId", operationId))
                    .retrieve().toBodilessEntity();
            return true;
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 409 || status == 404) {
                return false;
            }
            throw new Unavailable("Inventory guarantee could not be confirmed");
        } catch (RestClientException exception) {
            throw new Unavailable("Inventory guarantee could not be confirmed");
        }
    }
}
