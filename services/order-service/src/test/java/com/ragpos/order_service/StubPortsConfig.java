package com.ragpos.order_service;

import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.port.out.CustomerPort;
import com.ragpos.order_service.application.port.out.InventoryPort;
import com.ragpos.order_service.application.port.out.PaymentPort;
import com.ragpos.order_service.application.port.out.ProductPort;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** In-memory Product, Customer, Inventory and Payment lookups; the HTTP clients are covered by those services' own tests. */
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

    /** Mimics Inventory: per-product available stock, one ACTIVE hold per order, all-or-nothing. */
    public static class InMemoryInventoryPort implements InventoryPort {
        public final Map<UUID, BigDecimal> available = new HashMap<>();
        public final Map<UUID, ReservationResult> holdsByOrder = new LinkedHashMap<>();
        public final List<UUID> released = new ArrayList<>();
        public int reserveCalls;

        @Override
        public ReservationResult reserve(UUID tenantId, UUID actorUserId, UUID orderId, List<ReservationLine> lines) {
            reserveCalls++;
            ReservationResult existing = holdsByOrder.get(orderId);
            if (existing != null) {
                return existing;
            }
            Map<String, String> shortages = new LinkedHashMap<>();
            for (ReservationLine line : lines) {
                BigDecimal onHand = available.getOrDefault(line.productId(), BigDecimal.ZERO);
                if (onHand.compareTo(line.quantity()) < 0) {
                    shortages.put(line.productId().toString(), "Kha dung " + onHand + ", can " + line.quantity());
                }
            }
            if (!shortages.isEmpty()) {
                throw new DomainException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK", "Khong du hang de giu.", shortages);
            }
            lines.forEach(l -> available.merge(l.productId(), l.quantity().negate(), BigDecimal::add));
            ReservationResult hold = new ReservationResult(UUID.randomUUID(), Instant.now().plus(Duration.ofMinutes(10)));
            holdsByOrder.put(orderId, hold);
            return hold;
        }

        @Override
        public void release(UUID tenantId, UUID actorUserId, UUID reservationId, String reason) {
            released.add(reservationId);
            holdsByOrder.values().removeIf(h -> h.reservationId().equals(reservationId));
        }
    }

    public static class InMemoryPaymentPort implements PaymentPort {
        public final Map<UUID, PaymentSnapshot> byOrder = new HashMap<>();

        @Override
        public Optional<PaymentSnapshot> find(UUID tenantId, UUID actorUserId, UUID paymentId) {
            return byOrder.values().stream().filter(p -> p.paymentId().equals(paymentId)).findFirst();
        }

        @Override
        public Optional<PaymentSnapshot> latestForOrder(UUID tenantId, UUID actorUserId, UUID orderId) {
            return Optional.ofNullable(byOrder.get(orderId));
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

    @Bean
    @Primary
    InMemoryInventoryPort inMemoryInventoryPort() {
        return new InMemoryInventoryPort();
    }

    @Bean
    @Primary
    InMemoryPaymentPort inMemoryPaymentPort() {
        return new InMemoryPaymentPort();
    }
}
