package com.ragpos.report_service.application.port.out;

import com.fasterxml.jackson.annotation.JsonAlias;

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

    public record CompletedOrder(@JsonAlias("tenant_id") UUID tenantId,
                                 @JsonAlias("order_id") UUID orderId,
                                 @JsonAlias("order_number") String orderNumber,
                                 @JsonAlias("completed_at") Instant completedAt,
                                 String currency,
                                 @JsonAlias("total_amount") BigDecimal totalAmount,
                                 @JsonAlias("payment_id") UUID paymentId,
                                 @JsonAlias("stock_operation_id") UUID stockOperationId,
                                 List<Item> items,
                                 /** CASH, TRANSFER or QR; absent (older events) counts as CASH. */
                                 @JsonAlias("payment_method") String paymentMethod) {
        public record Item(@JsonAlias("order_item_id") UUID orderItemId,
                           @JsonAlias("product_id") UUID productId,
                           String sku,
                           @JsonAlias("product_name") String productName,
                           @JsonAlias("unit") String unitCode,
                           BigDecimal quantity,
                           @JsonAlias("line_total_amount") BigDecimal lineTotalAmount) {
        }
    }

    /** {@code refundMethod} CASH or TRANSFER; absent (older events) counts as CASH. */
    public record SucceededRefund(UUID tenantId, UUID refundId, UUID orderId, Instant refundedAt, BigDecimal amount,
                                  String currency, List<Item> items, String refundMethod) {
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
