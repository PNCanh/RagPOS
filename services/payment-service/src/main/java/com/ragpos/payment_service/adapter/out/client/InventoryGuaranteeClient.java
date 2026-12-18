package com.ragpos.payment_service.adapter.out.client;

import java.util.Map;
import java.util.UUID;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.payment_service.application.command.CashPayment;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Cash collection asks Inventory to keep the reservation from expiring:
 * {@code POST {INVENTORY_SERVICE_URL}/internal/inventory/reservations/{rid}/guarantee {orderId, operationId}}.
 * 200 = guaranteed, 409/404 = definitive refusal; anything else throws so the cash operation stays pending.
 * Only registered when the inventory URL is configured, so cash keeps answering UNAVAILABLE otherwise.
 */
@Component
@ConditionalOnExpression("!'${ragpos.clients.inventory-url:}'.isBlank()")
class InventoryGuaranteeClient implements CashPayment.Inventory {

    private final RestClient client;

    InventoryGuaranteeClient(InternalRestClientFactory clients, @Value("${ragpos.clients.inventory-url}") String inventoryUrl) {
        this.client = clients.forBaseUrl(inventoryUrl);
    }

    @Override
    public boolean guarantee(UUID tenantId, UUID orderId, UUID reservationId, UUID operationId) {
        String[] headers = InternalRestClientFactory.tenantHeaders(tenantId, null);
        int status = client.post().uri("/internal/inventory/reservations/{reservationId}/guarantee", reservationId)
                .headers(h -> {
                    for (int i = 0; i < headers.length; i += 2) {
                        h.set(headers[i], headers[i + 1]);
                    }
                })
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("orderId", orderId, "operationId", operationId))
                .exchange((request, response) -> response.getStatusCode().value());
        return switch (status) {
            case 200 -> true;
            case 404, 409 -> false;
            default -> throw new IllegalStateException("Inventory guarantee returned HTTP " + status);
        };
    }
}
