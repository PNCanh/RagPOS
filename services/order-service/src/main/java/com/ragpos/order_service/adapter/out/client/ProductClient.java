package com.ragpos.order_service.adapter.out.client;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.port.out.ProductPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
public class ProductClient implements ProductPort {

    private final RestClient productRestClient;

    public ProductClient(RestClient productRestClient) {
        this.productRestClient = productRestClient;
    }

    @Override
    public List<ProductSnapshot> findByIds(UUID tenantId, UUID actorUserId, List<UUID> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }
        String ids = productIds.stream().map(UUID::toString).collect(Collectors.joining(","));
        try {
            List<ProductSnapshot> result = productRestClient.get()
                    .uri("/internal/products/batch?ids={ids}", ids)
                    .headers(h -> {
                        String[] pairs = InternalRestClientFactory.tenantHeaders(tenantId, actorUserId);
                        for (int i = 0; i < pairs.length; i += 2) {
                            if (!pairs[i + 1].isEmpty()) h.set(pairs[i], pairs[i + 1]);
                        }
                    })
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
            return result == null ? List.of() : result;
        } catch (ResourceAccessException ex) {
            throw DomainException.serviceUnavailable("PRODUCT_UNAVAILABLE",
                    "Dịch vụ sản phẩm không phản hồi; không dùng dữ liệu cũ. Vui lòng thử lại.");
        }
    }
}
