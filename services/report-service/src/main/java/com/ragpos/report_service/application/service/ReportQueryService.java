package com.ragpos.report_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.report_service.adapter.out.persistence.ReportQueryRepository;
import com.ragpos.report_service.adapter.out.persistence.ReportQueryRepository.DailyRow;
import com.ragpos.report_service.adapter.out.persistence.ReportQueryRepository.MethodTotals;
import com.ragpos.report_service.adapter.out.persistence.ReportQueryRepository.ProductAggregate;
import com.ragpos.report_service.adapter.out.persistence.ReportQueryRepository.ProductName;
import com.ragpos.report_service.adapter.out.persistence.SyncStateRepository;
import com.ragpos.report_service.adapter.out.persistence.SyncStateRepository.SyncState;
import com.ragpos.report_service.application.query.ReportViews.PaymentMethodTotals;
import com.ragpos.report_service.application.query.ReportViews.ProductReport;
import com.ragpos.report_service.application.query.ReportViews.ProductRow;
import com.ragpos.report_service.application.query.ReportViews.RevenueReport;
import com.ragpos.report_service.application.query.ReportViews.RevenueRow;
import com.ragpos.report_service.application.query.ReportViews.RevenueTotals;
import com.ragpos.report_service.application.query.ReportViews.SyncInfo;
import com.ragpos.report_service.configuration.ReportProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * FR-REP03/04: revenue by day / ISO week (Monday first) / month and by product, read straight from the daily
 * aggregates. Periods with no sales are still listed (zero rows) so charts keep a continuous axis.
 */
@Service
public class ReportQueryService {

    public static final int MAX_RANGE_DAYS = 366;

    private final ReportQueryRepository queries;
    private final SyncStateRepository syncStates;
    private final ReportProperties properties;

    public ReportQueryService(ReportQueryRepository queries, SyncStateRepository syncStates, ReportProperties properties) {
        this.queries = queries;
        this.syncStates = syncStates;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public RevenueReport revenue(UUID tenantId, LocalDate from, LocalDate to, String groupBy) {
        validateRange(from, to);
        String grouping = groupBy == null || groupBy.isBlank() ? "day" : groupBy.toLowerCase();
        if (!List.of("day", "week", "month").contains(grouping)) {
            throw DomainException.badRequest("INVALID_GROUP_BY", "groupBy phải là day, week hoặc month.");
        }
        Scope scope = scope(tenantId);
        Map<String, RevenueRow> rows = new LinkedHashMap<>();
        for (LocalDate start = periodStart(from, grouping); !start.isAfter(to); start = nextPeriod(start, grouping)) {
            LocalDate end = nextPeriod(start, grouping).minusDays(1);
            rows.put(key(start, grouping), new RevenueRow(key(start, grouping), start, end, label(start, grouping),
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0));
        }
        for (DailyRow day : queries.daily(tenantId, scope.timeZone(), scope.currency(), from, to)) {
            String key = key(periodStart(day.date(), grouping), grouping);
            RevenueRow row = rows.get(key);
            BigDecimal sales = row.salesAmount().add(day.salesAmount());
            BigDecimal refund = row.refundAmount().add(day.refundAmount());
            rows.put(key, new RevenueRow(row.period(), row.periodStart(), row.periodEnd(), row.label(), sales, refund, sales.subtract(refund),
                    row.completedOrderCount() + day.completedOrderCount()));
        }
        List<RevenueRow> list = new ArrayList<>(rows.values());
        MethodTotals methods = queries.methodTotals(tenantId, scope.timeZone(), scope.currency(), from, to);
        return new RevenueReport(from, to, grouping, scope.timeZone(), scope.currency(), scope.sync(), totals(list), list,
                new PaymentMethodTotals(methods.cashSales(), methods.transferSales(), methods.cashRefund(), methods.transferRefund()));
    }

    @Transactional(readOnly = true)
    public ProductReport products(UUID tenantId, LocalDate from, LocalDate to, String sort, UUID productId) {
        validateRange(from, to);
        String ordering = sort == null || sort.isBlank() ? "revenue" : sort.toLowerCase();
        if (!List.of("revenue", "quantity").contains(ordering)) {
            throw DomainException.badRequest("INVALID_SORT", "sort phải là revenue hoặc quantity.");
        }
        Scope scope = scope(tenantId);
        Map<UUID, ProductName> names = queries.productNames(tenantId);
        List<ProductRow> rows = new ArrayList<>();
        for (ProductAggregate p : queries.products(tenantId, scope.timeZone(), scope.currency(), from, to, productId)) {
            ProductName name = names.get(p.productId());
            rows.add(new ProductRow(p.productId(), name == null ? null : name.sku(), name == null ? null : name.productName(), p.unitCode(),
                    p.soldQuantity(), p.returnedQuantity(), p.soldQuantity().subtract(p.returnedQuantity()), p.salesAmount(), p.refundAmount(),
                    p.salesAmount().subtract(p.refundAmount())));
        }
        Comparator<ProductRow> byRevenue = Comparator.comparing(ProductRow::netAmount).reversed();
        Comparator<ProductRow> byQuantity = Comparator.comparing(ProductRow::netQuantity).reversed();
        rows.sort(("quantity".equals(ordering) ? byQuantity.thenComparing(byRevenue) : byRevenue.thenComparing(byQuantity))
                .thenComparing(r -> r.productId().toString()));
        BigDecimal sales = BigDecimal.ZERO;
        BigDecimal refund = BigDecimal.ZERO;
        for (ProductRow row : rows) {
            sales = sales.add(row.salesAmount());
            refund = refund.add(row.refundAmount());
        }
        long orders = queries.daily(tenantId, scope.timeZone(), scope.currency(), from, to).stream().mapToLong(DailyRow::completedOrderCount).sum();
        BigDecimal unallocated = queries.unallocatedRefunds(tenantId, scope.timeZone(), scope.currency(), from, to);
        return new ProductReport(from, to, ordering, productId, scope.timeZone(), scope.currency(), scope.sync(),
                new RevenueTotals(sales, refund, sales.subtract(refund), orders), unallocated, rows);
    }

    private record Scope(String timeZone, String currency, SyncInfo sync) {
    }

    /** A tenant Report has never heard of reports zeros under the default zone; its sync status says NO_DATA. */
    private Scope scope(UUID tenantId) {
        SyncState state = syncStates.find(tenantId).orElse(null);
        if (state == null) {
            return new Scope(properties.getDefaultTimeZone(), properties.getDefaultCurrency(), new SyncInfo(0, null, "NO_DATA", null));
        }
        return new Scope(state.timeZone(), state.currency().trim(),
                new SyncInfo(state.dataVersion(), state.lastDataAppliedAt(), state.syncStatus(), state.lastSuccessfulReconcileAt()));
    }

    static void validateRange(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw DomainException.badRequest("INVALID_RANGE", "Cần cả từ ngày và đến ngày.");
        }
        if (to.isBefore(from)) {
            throw DomainException.badRequest("INVALID_RANGE", "Đến ngày phải không trước từ ngày.");
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_RANGE_DAYS) {
            throw DomainException.badRequest("INVALID_RANGE", "Khoảng báo cáo tối đa " + MAX_RANGE_DAYS + " ngày.");
        }
    }

    private static RevenueTotals totals(List<RevenueRow> rows) {
        BigDecimal sales = BigDecimal.ZERO;
        BigDecimal refund = BigDecimal.ZERO;
        long orders = 0;
        for (RevenueRow row : rows) {
            sales = sales.add(row.salesAmount());
            refund = refund.add(row.refundAmount());
            orders += row.completedOrderCount();
        }
        return new RevenueTotals(sales, refund, sales.subtract(refund), orders);
    }

    static LocalDate periodStart(LocalDate date, String grouping) {
        return switch (grouping) {
            case "week" -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case "month" -> date.withDayOfMonth(1);
            default -> date;
        };
    }

    static LocalDate nextPeriod(LocalDate start, String grouping) {
        return switch (grouping) {
            case "week" -> start.plusWeeks(1);
            case "month" -> start.plusMonths(1);
            default -> start.plusDays(1);
        };
    }

    static String key(LocalDate start, String grouping) {
        return switch (grouping) {
            case "week" -> start.get(IsoFields.WEEK_BASED_YEAR) + "-W" + String.format("%02d", start.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
            case "month" -> start.getYear() + "-" + String.format("%02d", start.getMonthValue());
            default -> start.toString();
        };
    }

    static String label(LocalDate start, String grouping) {
        return switch (grouping) {
            case "week" -> "Tuần " + start.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) + "/" + start.get(IsoFields.WEEK_BASED_YEAR);
            case "month" -> "Tháng " + start.getMonthValue() + "/" + start.getYear();
            default -> String.format("%02d/%02d/%d", start.getDayOfMonth(), start.getMonthValue(), start.getYear());
        };
    }
}
