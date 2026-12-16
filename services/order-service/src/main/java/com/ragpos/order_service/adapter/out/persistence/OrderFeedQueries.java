package com.ragpos.order_service.adapter.out.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Read models served to other services: Report's completed-orders feed and Inventory's payment-state probe.
 * <p>
 * Payment state rule (reads only Order's own tables; Payment is never called):
 * SUCCEEDED when the order carries a payment (orders.payment_id / paid_at / a post-payment status) or a
 * checkout operation SUCCEEDED; else PENDING when a CASH_CHECKOUT / QR_CHECKOUT operation (request_key =
 * orderId or orderId:*) is PROCESSING and, for QR, its optional result_data.expires_at is still in the
 * future; else NONE. A FAILED / EXPIRED / lapsed QR is therefore NONE so Inventory may expire the hold.
 */
@Repository
public class OrderFeedQueries {

    public static final int MAX_PAGE_SIZE = 500;

    private final JdbcClient jdbc;

    OrderFeedQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public CompletedPage completed(UUID tenantId, Instant since, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("page must be >= 0 and size between 1 and " + MAX_PAGE_SIZE);
        }
        OffsetDateTime from = since.atOffset(ZoneOffset.UTC);
        long total = jdbc.sql("""
                SELECT count(*) FROM orders
                WHERE tenant_id = :tenant AND completed_at IS NOT NULL AND completed_at >= :since
                """).param("tenant", tenantId).param("since", from).query(Long.class).single();
        Map<UUID, CompletedOrder> orders = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT order_id, order_number, completed_at, currency, total_amount, payment_id, stock_operation_id
                FROM orders
                WHERE tenant_id = :tenant AND completed_at IS NOT NULL AND completed_at >= :since
                ORDER BY completed_at, order_id LIMIT :size OFFSET :offset
                """).param("tenant", tenantId).param("since", from).param("size", size)
                .param("offset", (long) page * size)
                .query((row, index) -> {
                    UUID id = row.getObject("order_id", UUID.class);
                    orders.put(id, new CompletedOrder(tenantId, id, row.getString("order_number"),
                            row.getObject("completed_at", OffsetDateTime.class).toInstant(),
                            row.getString("currency"), row.getBigDecimal("total_amount"),
                            row.getObject("payment_id", UUID.class), row.getObject("stock_operation_id", UUID.class),
                            new ArrayList<>()));
                    return id;
                }).list();
        if (!orders.isEmpty()) {
            jdbc.sql("""
                    SELECT order_id, order_item_id, product_id, sku_snapshot, product_name_snapshot, unit_snapshot,
                           quantity, line_total_amount
                    FROM order_items WHERE tenant_id = :tenant AND order_id IN (:ids) ORDER BY order_item_id
                    """).param("tenant", tenantId).param("ids", List.copyOf(orders.keySet()))
                    .query((row, index) -> orders.get(row.getObject("order_id", UUID.class)).items().add(
                            new CompletedItem(row.getObject("order_item_id", UUID.class),
                                    row.getObject("product_id", UUID.class), row.getString("sku_snapshot"),
                                    row.getString("product_name_snapshot"), row.getString("unit_snapshot"),
                                    row.getBigDecimal("quantity"), row.getBigDecimal("line_total_amount"))))
                    .list();
        }
        int totalPages = (int) ((total + size - 1) / size);
        return new CompletedPage(List.copyOf(orders.values()), page, totalPages);
    }

    public Optional<PaymentState> paymentState(UUID tenantId, UUID orderId) {
        Optional<OrderRow> order = jdbc.sql("""
                SELECT status, payment_id, paid_at FROM orders WHERE tenant_id = :tenant AND order_id = :order
                """).param("tenant", tenantId).param("order", orderId)
                .query((row, index) -> new OrderRow(row.getString("status"), row.getObject("payment_id", UUID.class),
                        row.getObject("paid_at", OffsetDateTime.class) != null)).optional();
        if (order.isEmpty()) {
            return Optional.empty();
        }
        OrderRow current = order.get();
        List<Operation> operations = jdbc.sql("""
                SELECT operation_type, status, result_data ->> 'payment_id' AS payment_id,
                       result_data ->> 'expires_at' AS expires_at
                FROM operation_requests
                WHERE tenant_id = :tenant AND operation_type IN ('CASH_CHECKOUT', 'QR_CHECKOUT')
                  AND status IN ('PROCESSING', 'SUCCEEDED')
                  AND (request_key = :key OR request_key LIKE :prefix)
                """).param("tenant", tenantId).param("key", orderId.toString())
                .param("prefix", orderId + ":%")
                .query((row, index) -> new Operation(row.getString("operation_type"), row.getString("status"),
                        parseUuid(row.getString("payment_id")), row.getString("expires_at"))).list();

        UUID paymentId = current.paymentId();
        boolean succeeded = paymentId != null || current.paid()
                || List.of("PAID_PENDING_STOCK", "COMPLETED", "RETURN_PROCESSING", "PARTIALLY_RETURNED", "RETURNED")
                        .contains(current.status())
                || operations.stream().anyMatch(op -> "SUCCEEDED".equals(op.status()));
        if (succeeded) {
            if (paymentId == null) {
                paymentId = operations.stream().filter(op -> op.paymentId() != null)
                        .map(Operation::paymentId).findFirst().orElse(null);
            }
            return Optional.of(new PaymentState(orderId, current.status(), paymentId, "SUCCEEDED"));
        }
        Instant now = Instant.now();
        Optional<Operation> live = operations.stream().filter(op -> live(op, now)).findFirst();
        return Optional.of(new PaymentState(orderId, current.status(),
                live.map(Operation::paymentId).orElse(null), live.isPresent() ? "PENDING" : "NONE"));
    }

    private static boolean live(Operation operation, Instant now) {
        if (!"PROCESSING".equals(operation.status())) {
            return false;
        }
        if (!"QR_CHECKOUT".equals(operation.type()) || operation.expiresAt() == null) {
            return true;
        }
        try {
            return Instant.parse(operation.expiresAt()).isAfter(now);
        } catch (RuntimeException unparsable) {
            return true; // cannot prove it is dead: keep the hold
        }
    }

    private static UUID parseUuid(String value) {
        try {
            return value == null ? null : UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private record OrderRow(String status, UUID paymentId, boolean paid) {
    }

    private record Operation(String type, String status, UUID paymentId, String expiresAt) {
    }

    public record CompletedPage(List<CompletedOrder> items, int page, int totalPages) {
    }

    public record CompletedOrder(UUID tenantId, UUID orderId, String orderNumber, Instant completedAt,
                                 String currency, BigDecimal totalAmount, UUID paymentId, UUID stockOperationId,
                                 List<CompletedItem> items) {
    }

    public record CompletedItem(UUID orderItemId, UUID productId, String sku, String productName, String unit,
                                BigDecimal quantity, BigDecimal lineTotalAmount) {
    }

    public record PaymentState(UUID orderId, String orderStatus, UUID paymentId, String paymentState) {
    }
}
