package com.ragpos.report_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The two facts Report consumes. The same records are read from the OrderCompleted / RefundSucceeded event
 * payloads and from the reconciliation feeds, so both channels apply identically. Extra fields are ignored.
 */
public final class SourceFeeds {

    private SourceFeeds() {
    }

    public record CompletedOrder(UUID tenantId, UUID orderId, String orderNumber, Instant completedAt, String currency,
                                 BigDecimal totalAmount, UUID paymentId, UUID stockOperationId, List<Item> items) {
        public record Item(UUID orderItemId, UUID productId, String sku, String productName, String unitCode,
                           BigDecimal quantity, BigDecimal lineTotalAmount) {
        }
    }

    public record SucceededRefund(UUID tenantId, UUID refundId, UUID orderId, Instant refundedAt, BigDecimal amount,
                                  String currency, List<Item> items) {
        public record Item(UUID orderItemId, BigDecimal returnedQuantity, BigDecimal allocatedAmount) {
        }
    }

    public record FeedPage<T>(List<T> items, int page, int totalPages) {
    }

    /** Sales' completed-orders feed, narrowed to one tenant. */
    public interface SalesFeedPort {
        FeedPage<CompletedOrder> completedSince(UUID tenantId, Instant since, int page);
    }

    /** Payment's succeeded-refunds feed (all tenants; the caller filters). */
    public interface PaymentFeedPort {
        FeedPage<SucceededRefund> succeededSince(Instant since, int page);
    }
}
