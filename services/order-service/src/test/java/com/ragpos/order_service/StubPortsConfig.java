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

    /** Mimics Inventory: per-product available stock, one ACTIVE hold per order, all-or-nothing, commit keyed by order. */
    public static class InMemoryInventoryPort implements InventoryPort {
        public final Map<UUID, BigDecimal> available = new HashMap<>();
        public final Map<UUID, ReservationResult> holdsByOrder = new LinkedHashMap<>();
        /** reservationId -> ACTIVE | RELEASED | EXPIRED | COMMITTED */
        public final Map<UUID, String> holdStatus = new HashMap<>();
        public final Map<UUID, UUID> commitsByOrder = new HashMap<>();
        public final List<UUID> released = new ArrayList<>();
        public int reserveCalls;
        public int commitCalls;
        /** When true every commit answers 503, like an Inventory outage. */
        public boolean commitUnavailable;

        public void reset() {
            available.clear();
            holdsByOrder.clear();
            holdStatus.clear();
            commitsByOrder.clear();
            released.clear();
            reserveCalls = 0;
            commitCalls = 0;
            commitUnavailable = false;
        }

        /** Simulates the expiry scheduler on Inventory's side. */
        public void expire(UUID reservationId) {
            holdStatus.put(reservationId, "EXPIRED");
            holdsByOrder.values().removeIf(h -> h.reservationId().equals(reservationId));
        }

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
            holdStatus.put(hold.reservationId(), "ACTIVE");
            return hold;
        }

        @Override
        public Optional<ReservationSnapshot> find(UUID tenantId, UUID actorUserId, UUID reservationId) {
            String status = holdStatus.get(reservationId);
            return status == null ? Optional.empty() : Optional.of(new ReservationSnapshot(reservationId, status, null));
        }

        @Override
        public void release(UUID tenantId, UUID actorUserId, UUID reservationId, String reason) {
            released.add(reservationId);
            holdStatus.put(reservationId, "RELEASED");
            holdsByOrder.values().removeIf(h -> h.reservationId().equals(reservationId));
        }

        @Override
        public CommitOutcome commit(UUID tenantId, UUID actorUserId, UUID reservationId, UUID orderId) {
            commitCalls++;
            if (commitUnavailable) {
                throw DomainException.serviceUnavailable("INVENTORY_UNAVAILABLE", "Kho khong phan hoi.");
            }
            UUID replay = commitsByOrder.get(orderId);
            if (replay != null) {
                return new CommitOutcome(replay);
            }
            if (!"ACTIVE".equals(holdStatus.get(reservationId))) {
                throw DomainException.conflict("RESERVATION_NOT_ACTIVE", "Phieu giu hang khong con hieu luc.");
            }
            holdStatus.put(reservationId, "COMMITTED");
            holdsByOrder.remove(orderId);
            UUID operationId = UUID.randomUUID();
            commitsByOrder.put(orderId, operationId);
            return new CommitOutcome(operationId);
        }
    }

    /** Mimics Payment: CASH settles at once, QR stays PENDING until the test settles it. */
    public static class InMemoryPaymentPort implements PaymentPort {
        public final Map<UUID, PaymentSnapshot> byOrder = new HashMap<>();
        public final Map<UUID, PaymentSnapshot> byId = new HashMap<>();
        public final List<UUID> expired = new ArrayList<>();
        public int createCalls;
        public final Map<UUID, RefundSnapshot> refundsByReturn = new LinkedHashMap<>();
        public int refundCalls;
        /** When true refunds stay PENDING (an asynchronous provider) until the test posts the refund-result. */
        public boolean refundPending;

        public void reset() {
            byOrder.clear();
            byId.clear();
            expired.clear();
            createCalls = 0;
            refundsByReturn.clear();
            refundCalls = 0;
            refundPending = false;
        }

        public void put(UUID orderId, PaymentSnapshot payment) {
            byOrder.put(orderId, payment);
            byId.put(payment.paymentId(), payment);
        }

        public PaymentSnapshot settle(UUID paymentId, String status) {
            PaymentSnapshot p = byId.get(paymentId);
            PaymentSnapshot updated = new PaymentSnapshot(p.paymentId(), p.orderId(), p.method(), status, p.amount(), p.currency(),
                    p.cashReceived(), p.cashChange(), p.providerName(), p.qrPayload(), p.expiresAt(),
                    "SUCCEEDED".equals(status) ? Instant.now() : null, p.createdAt());
            put(p.orderId() == null ? paymentId : p.orderId(), updated);
            return updated;
        }

        @Override
        public Optional<PaymentSnapshot> find(UUID tenantId, UUID actorUserId, UUID paymentId) {
            return Optional.ofNullable(byId.get(paymentId));
        }

        @Override
        public Optional<PaymentSnapshot> latestForOrder(UUID tenantId, UUID actorUserId, UUID orderId) {
            return Optional.ofNullable(byOrder.get(orderId));
        }

        @Override
        public PaymentSnapshot create(UUID tenantId, UUID actorUserId, PaymentRequest request, String idempotencyKey) {
            createCalls++;
            PaymentSnapshot current = byOrder.get(request.orderId());
            if (current != null && current.isCollected()) {
                throw DomainException.conflict("PAYMENT_ALREADY_COLLECTED", "Don da thu tien.");
            }
            Instant now = Instant.now();
            PaymentSnapshot created;
            if ("CASH".equals(request.method())) {
                if (request.cashReceived() == null || request.cashReceived().compareTo(request.amount()) < 0) {
                    throw DomainException.badRequest("CASH_INSUFFICIENT", "Tien khach dua chua du.");
                }
                created = new PaymentSnapshot(UUID.randomUUID(), request.orderId(), "CASH", "SUCCEEDED", request.amount(), request.currency(),
                        request.cashReceived(), request.cashReceived().subtract(request.amount()), null, null, null, now, now);
            } else {
                created = new PaymentSnapshot(UUID.randomUUID(), request.orderId(), "QR", "PENDING", request.amount(), request.currency(),
                        null, null, "MOCK_VIETQR", "000201010212|" + request.orderId(), now.plus(Duration.ofMinutes(5)), null, now);
            }
            put(request.orderId(), created);
            return created;
        }

        @Override
        public RefundSnapshot refund(UUID tenantId, UUID actorUserId, UUID paymentId, RefundRequest request) {
            refundCalls++;
            RefundSnapshot replay = refundsByReturn.get(request.returnId());
            if (replay != null) {
                return replay;
            }
            PaymentSnapshot payment = byId.get(paymentId);
            if (payment == null || !payment.isCollected()) {
                throw DomainException.conflict("PAYMENT_NOT_COLLECTED", "Chi hoan tien cho giao dich da thu.");
            }
            if (request.amount().compareTo(payment.amount()) > 0) {
                throw DomainException.conflict("REFUND_EXCEEDS_PAYMENT", "Tong hoan vuot so tien da thu.");
            }
            RefundSnapshot refund = new RefundSnapshot(UUID.randomUUID(), paymentId, request.returnId(),
                    refundPending ? "PENDING" : "SUCCEEDED", request.amount(), refundPending ? null : Instant.now());
            refundsByReturn.put(request.returnId(), refund);
            return refund;
        }

        @Override
        public void expire(UUID tenantId, UUID actorUserId, UUID paymentId) {
            expired.add(paymentId);
            if (byId.containsKey(paymentId)) {
                settle(paymentId, "EXPIRED");
            }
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
