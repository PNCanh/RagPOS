package com.ragpos.product_service.adapter.out.client;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.DomainException;
import com.ragpos.product_service.application.port.out.InventoryPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.UUID;

/** Calls inventory-service {@code POST /internal/balances} so a new product starts with S = 0 (SRS 2.2.3.5). */
@Component
public class InventoryClient implements InventoryPort {

    private static final Logger log = LoggerFactory.getLogger(InventoryClient.class);

    private final RestClient inventoryRestClient;

    public InventoryClient(RestClient inventoryRestClient) {
        this.inventoryRestClient = inventoryRestClient;
    }

    @Override
    public void initializeBalance(UUID tenantId, UUID actorUserId, UUID productId, String unitCode, int quantityScale) {
        try {
            inventoryRestClient.post()
                    .uri("/internal/balances")
                    .headers(h -> {
                        String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, actorUserId);
                        for (int i = 0; i < pairs.length; i += 2) {
                            if (!pairs[i + 1].isEmpty()) h.set(pairs[i], pairs[i + 1]);
                        }
                    })
                    .body(Map.of("productId", productId, "unitCode", unitCode, "quantityScale", quantityScale))
                    .retrieve()
                    .toBodilessEntity();
        } catch (HttpStatusCodeException ex) {
            log.warn("Inventory refused balance initialisation for product {}: {} {}", productId, ex.getStatusCode(), ex.getResponseBodyAsString());
            throw DomainException.conflict("INVENTORY_REJECTED", "Kho từ chối khởi tạo tồn cho sản phẩm: " + ex.getStatusCode().value());
        } catch (ResourceAccessException ex) {
            log.warn("Inventory unreachable while creating product {}: {}", productId, ex.getMessage());
            throw DomainException.serviceUnavailable("INVENTORY_UNAVAILABLE", "Dịch vụ kho không phản hồi; sản phẩm chưa được tạo. Vui lòng thử lại.");
        }
    }
}
