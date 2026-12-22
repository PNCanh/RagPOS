package com.ragpos.report_service.adapter.out.persistence;

import com.ragpos.report_service.application.port.out.SourceFeeds.CompletedOrder;
import com.ragpos.report_service.application.port.out.SourceFeeds.SucceededRefund;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Fact tables (report_orders, items, refunds) and the two daily aggregates, all keyed by tenant. */
@Repository
public class ReportFactRepository {

    public record OrderHead(BigDecimal totalAmount, String currency) {
    }

    public record SoldLine(UUID productId, String unitCode) {
    }

    private final JdbcTemplate jdbc;

    public ReportFactRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean orderExists(UUID tenantId, UUID orderId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM report_orders WHERE tenant_id = ? AND order_id = ?", Integer.class, tenantId, orderId);
        return n != null && n > 0;
    }

    public boolean refundExists(UUID tenantId, UUID refundId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM report_refunds WHERE tenant_id = ? AND refund_id = ?", Integer.class, tenantId, refundId);
        return n != null && n > 0;
    }

    /** Locks the order so concurrent refunds check the cumulative total one at a time. */
    public Optional<OrderHead> lockOrder(UUID tenantId, UUID orderId) {
        return jdbc.query("SELECT total_amount, currency FROM report_orders WHERE tenant_id = ? AND order_id = ? FOR UPDATE",
                (rs, i) -> new OrderHead(rs.getBigDecimal("total_amount"), rs.getString("currency")), tenantId, orderId).stream().findFirst();
    }

    public BigDecimal refundedSoFar(UUID tenantId, UUID orderId) {
        BigDecimal sum = jdbc.queryForObject("SELECT coalesce(sum(amount), 0) FROM report_refunds WHERE tenant_id = ? AND order_id = ?",
                BigDecimal.class, tenantId, orderId);
        return sum == null ? BigDecimal.ZERO : sum;
    }

    public void insertOrder(CompletedOrder order, UUID sourceEventRowId) {
        jdbc.update("""
                INSERT INTO report_orders (tenant_id, order_id, order_number, completed_at, total_amount, currency, payment_id,
                                           stock_operation_id, source_event_row_id, recorded_at, payment_method)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, now(), ?)
                """, order.tenantId(), order.orderId(), order.orderNumber(), at(order.completedAt()), order.totalAmount(), order.currency(),
                order.paymentId(), order.stockOperationId(), sourceEventRowId,
                "TRANSFER".equals(order.paymentMethod()) || "QR".equals(order.paymentMethod()) ? "TRANSFER" : "CASH");
        for (CompletedOrder.Item item : order.items()) {
            jdbc.update("""
                    INSERT INTO report_order_items (tenant_id, order_item_id, order_id, product_id, sku_snapshot, product_name_snapshot,
                                                    unit_snapshot, quantity, line_total_amount, recorded_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, now())
                    """, order.tenantId(), item.orderItemId(), order.orderId(), item.productId(), item.sku(), item.productName(),
                    item.unitCode(), item.quantity(), item.lineTotalAmount());
        }
    }

    /** product/unit of the sold lines a refund points at; a missing line means the refund cannot be allocated. */
    public Map<UUID, SoldLine> soldLines(UUID tenantId, UUID orderId) {
        return jdbc.query("SELECT order_item_id, product_id, unit_snapshot FROM report_order_items WHERE tenant_id = ? AND order_id = ?",
                        (rs, i) -> Map.entry(rs.getObject("order_item_id", UUID.class),
                                new SoldLine(rs.getObject("product_id", UUID.class), rs.getString("unit_snapshot"))), tenantId, orderId)
                .stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public void insertRefund(SucceededRefund refund, List<SucceededRefund.Item> allocatedItems, BigDecimal allocatedAmount, UUID sourceEventRowId) {
        jdbc.update("""
                INSERT INTO report_refunds (tenant_id, refund_id, order_id, refunded_at, amount, currency, allocated_amount, source_event_row_id,
                                            recorded_at, refund_method)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), ?)
                """, refund.tenantId(), refund.refundId(), refund.orderId(), at(refund.refundedAt()), refund.amount(), refund.currency(),
                allocatedAmount, sourceEventRowId, "TRANSFER".equals(refund.refundMethod()) ? "TRANSFER" : "CASH");
        for (SucceededRefund.Item item : allocatedItems) {
            jdbc.update("""
                    INSERT INTO report_refund_items (tenant_id, refund_id, order_item_id, order_id, returned_quantity, allocated_amount, recorded_at)
                    VALUES (?, ?, ?, ?, ?, ?, now())
                    """, refund.tenantId(), refund.refundId(), item.orderItemId(), refund.orderId(),
                    item.returnedQuantity() == null ? BigDecimal.ZERO : item.returnedQuantity(), item.allocatedAmount());
        }
    }

    public void addDailySales(UUID tenantId, LocalDate date, String timeZone, String currency, BigDecimal amount, long version) {
        jdbc.update("""
                INSERT INTO daily_revenue (tenant_id, report_date, time_zone, currency, sales_amount, refund_amount, completed_order_count, data_version)
                VALUES (?, ?, ?, ?, ?, 0, 1, ?)
                ON CONFLICT (tenant_id, report_date, time_zone, currency) DO UPDATE
                SET sales_amount = daily_revenue.sales_amount + EXCLUDED.sales_amount,
                    completed_order_count = daily_revenue.completed_order_count + 1,
                    data_version = EXCLUDED.data_version,
                    updated_at = now()
                """, tenantId, date, timeZone, currency, amount, version);
    }

    public void addDailyRefund(UUID tenantId, LocalDate date, String timeZone, String currency, BigDecimal amount, long version) {
        jdbc.update("""
                INSERT INTO daily_revenue (tenant_id, report_date, time_zone, currency, sales_amount, refund_amount, completed_order_count, data_version)
                VALUES (?, ?, ?, ?, 0, ?, 0, ?)
                ON CONFLICT (tenant_id, report_date, time_zone, currency) DO UPDATE
                SET refund_amount = daily_revenue.refund_amount + EXCLUDED.refund_amount,
                    data_version = EXCLUDED.data_version,
                    updated_at = now()
                """, tenantId, date, timeZone, currency, amount, version);
    }

    public void addDailyProductSale(UUID tenantId, LocalDate date, String timeZone, String currency, UUID productId, String unitCode,
                                    BigDecimal quantity, BigDecimal amount, long version) {
        jdbc.update("""
                INSERT INTO daily_product_revenue (tenant_id, report_date, time_zone, currency, product_id, unit_code,
                                                   sold_quantity, returned_quantity, sales_amount, refund_amount, data_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, 0, ?)
                ON CONFLICT (tenant_id, report_date, time_zone, currency, product_id) DO UPDATE
                SET sold_quantity = daily_product_revenue.sold_quantity + EXCLUDED.sold_quantity,
                    sales_amount = daily_product_revenue.sales_amount + EXCLUDED.sales_amount,
                    data_version = EXCLUDED.data_version,
                    updated_at = now()
                """, tenantId, date, timeZone, currency, productId, unitCode, quantity, amount, version);
    }

    public void addDailyProductRefund(UUID tenantId, LocalDate date, String timeZone, String currency, UUID productId, String unitCode,
                                      BigDecimal returnedQuantity, BigDecimal amount, long version) {
        jdbc.update("""
                INSERT INTO daily_product_revenue (tenant_id, report_date, time_zone, currency, product_id, unit_code,
                                                   sold_quantity, returned_quantity, sales_amount, refund_amount, data_version)
                VALUES (?, ?, ?, ?, ?, ?, 0, ?, 0, ?, ?)
                ON CONFLICT (tenant_id, report_date, time_zone, currency, product_id) DO UPDATE
                SET returned_quantity = daily_product_revenue.returned_quantity + EXCLUDED.returned_quantity,
                    refund_amount = daily_product_revenue.refund_amount + EXCLUDED.refund_amount,
                    data_version = EXCLUDED.data_version,
                    updated_at = now()
                """, tenantId, date, timeZone, currency, productId, unitCode, returnedQuantity, amount, version);
    }

    private static OffsetDateTime at(java.time.Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
