package com.ragpos.order_service.application.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;

@Service
public class FindOrder {

    private final Store store;

    public FindOrder(Store store) {
        this.store = store;
    }

    public Optional<Result> execute(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId) {
        return store.find(tenantId, actorUserId, canReadAll, orderId);
    }

    public Optional<List<HistoryEntry>> history(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId) {
        return store.history(tenantId, actorUserId, canReadAll, orderId);
    }

    public Optional<Receipt> receipt(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId) {
        return store.receipt(tenantId, actorUserId, canReadAll, orderId);
    }

    public interface Store {
        Optional<Result> find(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId);
        Optional<List<HistoryEntry>> history(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId);
        Optional<Receipt> receipt(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId);
    }

    public record Result(UUID orderId, String orderNumber, UUID createdBy, Instant createdAt,
                         String status, BigDecimal totalAmount, String currency, List<Item> items) {
    }

    public record Item(UUID productId, String sku, String name, String unit, BigDecimal quantity,
                       BigDecimal unitPrice, BigDecimal totalAmount) {
    }

    public record Receipt(UUID orderId, String orderNumber, Instant completedAt, UUID paymentId,
                          BigDecimal totalAmount, String currency, List<Item> items) {
    }

    public record HistoryEntry(String action, String oldStatus, String newStatus, UUID actorUserId,
                               Instant occurredAt) {
    }
}
