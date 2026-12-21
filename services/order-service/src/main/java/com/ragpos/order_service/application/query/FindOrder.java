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

    public OrderPage list(UUID tenantId, UUID actorUserId, boolean canReadAll, Filters filters) {
        List<Summary> rows = store.list(tenantId, actorUserId, canReadAll, filters);
        boolean hasNext = rows.size() > filters.size();
        List<Summary> items = hasNext ? rows.subList(0, filters.size()) : rows;
        return new OrderPage(List.copyOf(items), filters.page(), filters.size(), hasNext);
    }

    public Optional<List<HistoryEntry>> history(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId) {
        return store.history(tenantId, actorUserId, canReadAll, orderId);
    }

    public Optional<Receipt> receipt(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId) {
        return store.receipt(tenantId, actorUserId, canReadAll, orderId);
    }

    public interface Store {
        Optional<Result> find(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId);
        List<Summary> list(UUID tenantId, UUID actorUserId, boolean canReadAll, Filters filters);
        Optional<List<HistoryEntry>> history(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId);
        Optional<Receipt> receipt(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId);
    }

    public record Result(UUID orderId, String orderNumber, UUID createdBy, Instant createdAt,
                         String status, BigDecimal grossAmount, BigDecimal discountAmount, BigDecimal totalAmount,
                         String currency, List<Item> items, Instant updatedAt, Instant cancelledAt,
                         String cancellationReason, BigDecimal lineDiscountAmount, String orderDiscountType,
                         BigDecimal orderDiscountValue, BigDecimal orderDiscountAmount) {
    }

    public record Filters(String orderNumber, OrderStatus status, Instant createdFrom, Instant createdTo,
                          int page, int size) {
        public Filters {
            if (page < 0 || size < 1 || size > 100) {
                throw new IllegalArgumentException("Page must be nonnegative and size must be between 1 and 100");
            }
            if (createdFrom != null && createdTo != null && !createdFrom.isBefore(createdTo)) {
                throw new IllegalArgumentException("createdFrom must be earlier than createdTo");
            }
            if (orderNumber != null && (orderNumber.isBlank() || orderNumber.length() > 60
                    || orderNumber.indexOf(0) >= 0)) {
                throw new IllegalArgumentException("Order number must contain between 1 and 60 characters");
            }
        }
    }

    public enum OrderStatus {
        DRAFT, AWAITING_PAYMENT, PAID_PENDING_STOCK, COMPLETED, CANCELLED,
        RETURN_PROCESSING, PARTIALLY_RETURNED, RETURNED
    }

    public record Summary(UUID orderId, String orderNumber, UUID createdBy, Instant createdAt,
                          String status, BigDecimal totalAmount, String currency, Instant updatedAt,
                          BigDecimal grossAmount, BigDecimal discountAmount) {
    }

    public record OrderPage(List<Summary> items, int page, int size, boolean hasNext) {
    }

    public record Item(UUID orderItemId, UUID productId, String sku, String name, String unit, BigDecimal quantity,
                       BigDecimal unitPrice, BigDecimal grossAmount, BigDecimal discountAmount,
                       BigDecimal totalAmount, BigDecimal orderDiscountShare) {
    }

    public record Receipt(UUID orderId, String orderNumber, Instant completedAt, UUID paymentId,
                          BigDecimal grossAmount, BigDecimal discountAmount, BigDecimal totalAmount,
                          String currency, List<Item> items, BigDecimal cashReceived, BigDecimal cashChange) {
    }

    public record HistoryEntry(String action, String oldStatus, String newStatus, UUID actorUserId,
                               Instant occurredAt) {
    }
}
