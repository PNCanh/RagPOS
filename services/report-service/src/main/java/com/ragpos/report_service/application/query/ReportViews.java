package com.ragpos.report_service.application.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Read models of the two reports (FR-REP03/04); snapshots store them verbatim as JSON. */
public final class ReportViews {

    private ReportViews() {
    }

    /** How fresh the figures are (SRS: every report carries data_version and the sync state). */
    public record SyncInfo(long dataVersion, Instant lastDataAppliedAt, String syncStatus, Instant lastSuccessfulReconcileAt) {
    }

    public record RevenueRow(String period, LocalDate periodStart, LocalDate periodEnd, String label, BigDecimal salesAmount,
                             BigDecimal refundAmount, BigDecimal netAmount, long completedOrderCount) {
    }

    public record RevenueTotals(BigDecimal salesAmount, BigDecimal refundAmount, BigDecimal netAmount, long completedOrderCount) {
    }

    /** Sales (by completion day) and refunds (by refund day) of the whole range, split cash / bank transfer (QR counts as transfer). */
    public record PaymentMethodTotals(BigDecimal cashSalesAmount, BigDecimal transferSalesAmount, BigDecimal cashRefundAmount,
                                      BigDecimal transferRefundAmount) {
    }

    /** {@code byMethod} is null in snapshots taken before the split existed. */
    public record RevenueReport(LocalDate from, LocalDate to, String groupBy, String timeZone, String currency, SyncInfo sync,
                                RevenueTotals totals, List<RevenueRow> rows, PaymentMethodTotals byMethod) {
    }

    public record ProductRow(UUID productId, String sku, String productName, String unitCode, BigDecimal soldQuantity,
                             BigDecimal returnedQuantity, BigDecimal netQuantity, BigDecimal salesAmount, BigDecimal refundAmount,
                             BigDecimal netAmount) {
    }

    public record ProductReport(LocalDate from, LocalDate to, String sort, UUID productId, String timeZone, String currency, SyncInfo sync,
                                RevenueTotals totals, BigDecimal unallocatedRefundAmount, List<ProductRow> rows) {
    }

    public record SnapshotView(UUID snapshotId, String reportType, LocalDate startDate, LocalDate endDate, String timeZone, String currency,
                               long dataVersion, Instant dataUpdatedAt, String syncStatus, Instant createdAt, Instant expiresAt, Object result) {
    }

    public record ExportView(UUID exportId, UUID snapshotId, String status, String fileFormat, String fileName, String errorMessage,
                             Instant completedAt, Instant createdAt) {
    }
}
