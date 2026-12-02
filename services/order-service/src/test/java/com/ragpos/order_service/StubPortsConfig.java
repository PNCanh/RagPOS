package com.ragpos.order_service;

import com.ragpos.order_service.application.port.out.CustomerPort;
import com.ragpos.order_service.application.port.out.ProductPort;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** In-memory Product and Customer lookups; the HTTP clients are covered by those services' own tests. */
@TestConfiguration
public class StubPortsConfig {

    public static class InMemoryProductPort implements ProductPort {
        public final Map<UUID, ProductSnapshot> products = new HashMap<>();

        public ProductSnapshot add(String sku, String name, int scale, String price, String status) {
            ProductSnapshot p = new ProductSnapshot(UUID.randomUUID(), sku, name, scale == 0 ? "cai" : "kg", scale,
                    new BigDecimal(price), "VND", status);
            products.put(p.productId(), p);
            return p;
        }

        @Override
        public List<ProductSnapshot> findByIds(UUID tenantId, UUID actorUserId, List<UUID> productIds) {
            return productIds.stream().map(products::get).filter(p -> p != null).toList();
        }
    }

    public static class InMemoryCustomerPort implements CustomerPort {
        public final Map<UUID, CustomerSnapshot> customers = new HashMap<>();

        @Override
        public Optional<CustomerSnapshot> findById(UUID tenantId, UUID actorUserId, UUID customerId) {
            return Optional.ofNullable(customers.get(customerId));
        }
    }

    @Bean
    @Primary
    InMemoryProductPort inMemoryProductPort() {
        return new InMemoryProductPort();
    }

    @Bean
    @Primary
    InMemoryCustomerPort inMemoryCustomerPort() {
        return new InMemoryCustomerPort();
    }
}
