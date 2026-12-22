package com.ragpos.report_service.adapter.out.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Read side of the daily aggregates (FR-REP03/04). */
@Repository
public class ReportQueryRepository {

    public record DailyRow(LocalDate date, BigDecimal salesAmount, BigDecimal refundAmount, long completedOrderCount) {
    }

    public record ProductAggregate(UUID productId, String unitCode, BigDecimal soldQuantity, BigDecimal returnedQuantity,
                                   BigDecimal salesAmount, BigDecimal refundAmount) {
    }

    public record ProductName(String sku, String productName) {
    }

    public record MethodTotals(BigDecimal cashSales, BigDecimal transferSales, BigDecimal cashRefund, BigDecimal transferRefund) {
    }

    private final JdbcTemplate jdbc;

    public ReportQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<DailyRow> daily(UUID tenantId, String timeZone, String currency, LocalDate from, LocalDate to) {
        return jdbc.query("""
                SELECT report_date, sales_amount, refund_amount, completed_order_count
                FROM daily_revenue
                WHERE tenant_id = ? AND time_zone = ? AND currency = ? AND report_date BETWEEN ? AND ?
                ORDER BY report_date
                """, (rs, i) -> new DailyRow(rs.getObject("report_date", LocalDate.class), rs.getBigDecimal("sales_amount"),
                rs.getBigDecimal("refund_amount"), rs.getLong("completed_order_count")), tenantId, timeZone, currency, from, to);
    }

    public List<ProductAggregate> products(UUID tenantId, String timeZone, String currency, LocalDate from, LocalDate to, UUID productId) {
        List<Object> args = new ArrayList<>(List.of(tenantId, timeZone, currency, from, to));
        String filter = "";
        if (productId != null) {
            filter = " AND product_id = ?";
            args.add(productId);
        }
        return jdbc.query("""
                SELECT product_id, unit_code, sum(sold_quantity) AS sold, sum(returned_quantity) AS returned,
                       sum(sales_amount) AS sales, sum(refund_amount) AS refund
                FROM daily_product_revenue
                WHERE tenant_id = ? AND time_zone = ? AND currency = ? AND report_date BETWEEN ? AND ?
                """ + filter + " GROUP BY product_id, unit_code",
                (rs, i) -> new ProductAggregate(rs.getObject("product_id", UUID.class), rs.getString("unit_code"), rs.getBigDecimal("sold"),
                        rs.getBigDecimal("returned"), rs.getBigDecimal("sales"), rs.getBigDecimal("refund")), args.toArray());
    }

    /** Latest sku / name snapshot per product, from the sold lines Report holds. */
    public Map<UUID, ProductName> productNames(UUID tenantId) {
        Map<UUID, ProductName> names = new HashMap<>();
        jdbc.query("""
                SELECT DISTINCT ON (product_id) product_id, sku_snapshot, product_name_snapshot
                FROM report_order_items
                WHERE tenant_id = ?
                ORDER BY product_id, recorded_at DESC
                """, rs -> {
            names.put(rs.getObject("product_id", UUID.class), new ProductName(rs.getString("sku_snapshot"), rs.getString("product_name_snapshot")));
        }, tenantId);
        return names;
    }

    /** Sales by completion day and refunds by refund day in the tenant's zone, split by how the money moved. */
    public MethodTotals methodTotals(UUID tenantId, String timeZone, String currency, LocalDate from, LocalDate to) {
        return jdbc.queryForObject("""
                WITH sales AS (
                    SELECT coalesce(sum(total_amount) FILTER (WHERE payment_method = 'CASH'), 0) AS cash,
                           coalesce(sum(total_amount) FILTER (WHERE payment_method = 'TRANSFER'), 0) AS transfer
                    FROM report_orders
                    WHERE tenant_id = ? AND currency = ? AND (completed_at AT TIME ZONE ?)::date BETWEEN ? AND ?),
                refunds AS (
                    SELECT coalesce(sum(amount) FILTER (WHERE refund_method = 'CASH'), 0) AS cash,
                           coalesce(sum(amount) FILTER (WHERE refund_method = 'TRANSFER'), 0) AS transfer
                    FROM report_refunds
                    WHERE tenant_id = ? AND currency = ? AND (refunded_at AT TIME ZONE ?)::date BETWEEN ? AND ?)
                SELECT sales.cash AS cash_sales, sales.transfer AS transfer_sales,
                       refunds.cash AS cash_refund, refunds.transfer AS transfer_refund
                FROM sales, refunds
                """, (rs, i) -> new MethodTotals(rs.getBigDecimal("cash_sales"), rs.getBigDecimal("transfer_sales"),
                        rs.getBigDecimal("cash_refund"), rs.getBigDecimal("transfer_refund")),
                tenantId, currency, timeZone, from, to, tenantId, currency, timeZone, from, to);
    }

    /** Refund money that no sold line accounts for, by refund day in the tenant's zone. */
    public BigDecimal unallocatedRefunds(UUID tenantId, String timeZone, String currency, LocalDate from, LocalDate to) {
        BigDecimal sum = jdbc.queryForObject("""
                SELECT coalesce(sum(unallocated_amount), 0)
                FROM report_refunds
                WHERE tenant_id = ? AND currency = ? AND (refunded_at AT TIME ZONE ?)::date BETWEEN ? AND ?
                """, BigDecimal.class, tenantId, currency, timeZone, from, to);
        return sum == null ? BigDecimal.ZERO : sum;
    }
}
