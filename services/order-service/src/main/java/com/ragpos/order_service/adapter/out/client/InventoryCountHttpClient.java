package com.ragpos.order_service.adapter.out.client;

import com.ragpos.order_service.application.command.EditDraftOrder;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

@Component
public class InventoryCountHttpClient implements EditDraftOrder.CountCheck {

    private final InternalServiceClient service;

    public InventoryCountHttpClient(@Value("${order.clients.inventory-url:}") String url,
                                    @Value("${ORDER_INVENTORY_CREDENTIAL:}") String credential) {
        service = new InternalServiceClient(url, credential);
    }

    @Override
    public boolean isCounting(UUID tenant, UUID product) {
        try {
            return check(tenant, List.of(product)).getFirst().isBeingCounted();
        } catch (RestClientException unavailable) {
            // Draft edits do not reserve stock. Inventory enforces the lock on reserve.
            return false;
        }
    }

    public List<CountStatus> check(UUID tenantId, List<UUID> productIds) {
        var response = service.http().post().uri("/internal/inventory/products/count-status")
                .body(new Batch(tenantId, productIds)).retrieve().toEntity(Reply.class);
        Reply reply = response.getBody();
        if (response.getStatusCode().value() != 200 || reply == null || !tenantId.equals(reply.tenantId())
                || reply.items() == null || reply.items().size() != productIds.size()) {
            throw new RestClientException("Invalid inventory response");
        }
        var remaining = new HashSet<>(productIds);
        for (CountStatus item : reply.items()) {
            if (item == null || !remaining.remove(item.productId()) || item.isBeingCounted() == null
                    || item.hasPendingNegativeAdjustment() == null
                    || item.isBeingCounted() != (item.countSessionExpiresAt() != null)) {
                throw new RestClientException("Invalid inventory count status");
            }
        }
        return reply.items();
    }

    record Batch(UUID tenantId, List<UUID> productIds) {
    }

    record Reply(UUID tenantId, List<CountStatus> items) {
    }

    public record CountStatus(UUID productId, Boolean isBeingCounted, Instant countSessionExpiresAt,
                              Boolean hasPendingNegativeAdjustment) {
    }
}
