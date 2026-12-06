package com.ragpos.inventory_service;

import com.ragpos.inventory_service.application.port.out.SalesPort;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory stand-in for order-service's payment-state endpoint. */
@TestConfiguration
public class StubSalesConfig {

    public static class InMemorySalesPort implements SalesPort {
        public final Map<UUID, OrderPaymentState> states = new ConcurrentHashMap<>();

        public void set(UUID orderId, String paymentState) {
            states.put(orderId, new OrderPaymentState(orderId, "AWAITING_PAYMENT", null, paymentState));
        }

        @Override
        public Optional<OrderPaymentState> paymentState(UUID tenantId, UUID orderId) {
            return Optional.ofNullable(states.get(orderId));
        }
    }

    @Bean
    @Primary
    InMemorySalesPort inMemorySalesPort() {
        return new InMemorySalesPort();
    }
}
