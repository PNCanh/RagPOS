package com.ragpos.report_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.report_service.adapter.out.persistence.SnapshotExportRepository;
import com.ragpos.report_service.adapter.out.persistence.SnapshotExportRepository.ExportRow;
import com.ragpos.report_service.adapter.out.persistence.SnapshotExportRepository.SnapshotRow;
import com.ragpos.report_service.application.port.out.TenantPort;
import com.ragpos.report_service.application.query.ReportViews.ExportView;
import com.ragpos.report_service.application.query.ReportViews.ProductReport;
import com.ragpos.report_service.application.query.ReportViews.ProductRow;
import com.ragpos.report_service.application.query.ReportViews.RevenueReport;
import com.ragpos.report_service.application.query.ReportViews.RevenueRow;
import com.ragpos.report_service.application.query.ReportViews.SnapshotView;
import com.ragpos.report_service.application.query.ReportViews.SyncInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * FR-REP05: a snapshot freezes one report (figures + data_version + sync state) and an export is a CSV of a snapshot.
 * The CSV is rendered from the immutable snapshot on download, so nothing has to be stored on disk.
 */
@Service
public class SnapshotExportService {

    private static final Logger log = LoggerFactory.getLogger(SnapshotExportService.class);
    private static final int SNAPSHOT_DAYS = 30;
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter VN_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    public record SnapshotRequest(String reportType, LocalDate from, LocalDate to, String groupBy, String sort, UUID productId) {
    }

    private final SnapshotExportRepository store;
    private final ReportQueryService queries;
    private final TenantPort tenants;
    private final ObjectMapper objectMapper;

    public SnapshotExportService(SnapshotExportRepository store, ReportQueryService queries, TenantPort tenants, ObjectMapper objectMapper) {
        this.store = store;
        this.queries = queries;
        this.tenants = tenants;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public SnapshotView createSnapshot(UUID tenantId, UUID userId, SnapshotRequest request) {
        String type = request.reportType() == null ? "TIME" : request.reportType().toUpperCase();
        Object result;
        String timeZone;
        String currency;
        SyncInfo sync;
        Map<String, Object> filters = new LinkedHashMap<>();
        if ("TIME".equals(type)) {
            RevenueReport report = queries.revenue(tenantId, request.from(), request.to(), request.groupBy());
            filters.put("groupBy", report.groupBy());
            result = report;
            timeZone = report.timeZone();
            currency = report.currency();
            sync = report.sync();
        } else if ("PRODUCT".equals(type)) {
            ProductReport report = queries.products(tenantId, request.from(), request.to(), request.sort(), request.productId());
            filters.put("sort", report.sort());
            if (report.productId() != null) {
                filters.put("productId", report.productId().toString());
            }
            result = report;
            timeZone = report.timeZone();
            currency = report.currency();
            sync = report.sync();
        } else {
            throw DomainException.badRequest("INVALID_REPORT_TYPE", "reportType phải là TIME hoặc PRODUCT.");
        }
        UUID snapshotId = UUID.randomUUID();
        Instant expiresAt = Instant.now().plus(SNAPSHOT_DAYS, ChronoUnit.DAYS);
        store.insertSnapshot(snapshotId, tenantId, type, request.from(), request.to(), timeZone, currency, objectMapper.writeValueAsString(filters),
                sync.dataVersion(), objectMapper.writeValueAsString(result), sync.lastDataAppliedAt(), snapshotSyncStatus(sync.syncStatus()),
                userId, expiresAt);
        return getSnapshot(tenantId, snapshotId);
    }

    @Transactional(readOnly = true)
    public SnapshotView getSnapshot(UUID tenantId, UUID snapshotId) {
        return toView(requireSnapshot(tenantId, snapshotId));
    }

    /** Same request key → same export (UNIQUE (tenant_id, request_key)); the file is READY immediately. */
    @Transactional
    public ExportView createExport(UUID tenantId, UUID userId, UUID snapshotId, String requestKey) {
        if (requestKey == null || requestKey.isBlank()) {
            throw DomainException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Thiếu header Idempotency-Key.");
        }
        ExportRow existing = store.findExportByKey(tenantId, requestKey).orElse(null);
        if (existing != null) {
            if (!existing.snapshotId().equals(snapshotId)) {
                throw DomainException.conflict("IDEMPOTENCY_KEY_REUSED", "Khóa yêu cầu đã dùng cho một snapshot khác.");
            }
            return toView(existing);
        }
        SnapshotRow snapshot = requireSnapshot(tenantId, snapshotId);
        UUID exportId = UUID.randomUUID();
        String fileName = ("TIME".equals(snapshot.reportType()) ? "bao-cao-doanh-thu-" : "bao-cao-san-pham-")
                + snapshot.startDate() + "_" + snapshot.endDate() + ".csv";
        try {
            store.insertExport(exportId, tenantId, snapshotId, requestKey, userId, fileName, "snapshot:" + snapshotId);
        } catch (DuplicateKeyException race) {
            return toView(store.findExportByKey(tenantId, requestKey).orElseThrow());
        }
        return toView(store.findExport(tenantId, exportId).orElseThrow());
    }

    @Transactional(readOnly = true)
    public ExportView getExport(UUID tenantId, UUID exportId) {
        return toView(requireExport(tenantId, exportId));
    }

    public record ExportFile(String fileName, byte[] content) {
    }

    /** UTF-8 with BOM so Excel opens Vietnamese text correctly; metadata rows precede the column header. */
    @Transactional(readOnly = true)
    public ExportFile exportFile(UUID tenantId, UUID exportId) {
        ExportRow export = requireExport(tenantId, exportId);
        SnapshotRow snapshot = requireSnapshot(tenantId, export.snapshotId());
        String businessName = tenantId.toString();
        try {
            businessName = tenants.find(tenantId).map(TenantPort.TenantInfo::businessName).filter(n -> n != null && !n.isBlank()).orElse(businessName);
        } catch (RuntimeException ex) {
            log.warn("Auth unavailable while exporting; using the tenant id as business name: {}", ex.getMessage());
        }
        StringBuilder csv = new StringBuilder("﻿");
        row(csv, "Hộ kinh doanh", businessName);
        row(csv, "Loại báo cáo", "TIME".equals(snapshot.reportType()) ? "Doanh thu theo thời gian" : "Doanh thu theo sản phẩm");
        row(csv, "Từ ngày", VN_DATE.format(snapshot.startDate()), "Đến ngày", VN_DATE.format(snapshot.endDate()));
        row(csv, "Múi giờ", snapshot.timeZone(), "Tiền tệ", snapshot.currency().trim());
        row(csv, "Phiên bản dữ liệu", String.valueOf(snapshot.dataVersion()), "Trạng thái đồng bộ", snapshot.syncStatus());
        row(csv, "Dữ liệu cập nhật lúc", snapshot.dataUpdatedAt() == null ? "" : VN_TIME.format(snapshot.dataUpdatedAt().atZone(ZoneId.of(snapshot.timeZone()))),
                "Xuất lúc", VN_TIME.format(Instant.now().atZone(ZoneId.of(snapshot.timeZone()))));
        csv.append("\r\n");
        if ("TIME".equals(snapshot.reportType())) {
            RevenueReport report = objectMapper.readValue(snapshot.resultData(), RevenueReport.class);
            row(csv, "Kỳ", "Từ ngày", "Đến ngày", "Số đơn hoàn tất", "Doanh thu bán", "Tiền hoàn", "Doanh thu thuần");
            for (RevenueRow r : report.rows()) {
                row(csv, r.label(), VN_DATE.format(r.periodStart()), VN_DATE.format(r.periodEnd()), String.valueOf(r.completedOrderCount()),
                        money(r.salesAmount()), money(r.refundAmount()), money(r.netAmount()));
            }
            row(csv, "TỔNG CỘNG", "", "", String.valueOf(report.totals().completedOrderCount()), money(report.totals().salesAmount()),
                    money(report.totals().refundAmount()), money(report.totals().netAmount()));
        } else {
            ProductReport report = objectMapper.readValue(snapshot.resultData(), ProductReport.class);
            row(csv, "Mã SKU", "Sản phẩm", "Đơn vị", "SL bán", "SL trả", "SL thuần", "Doanh thu bán", "Tiền hoàn", "Doanh thu thuần");
            for (ProductRow r : report.rows()) {
                row(csv, r.sku() == null ? r.productId().toString() : r.sku(), r.productName() == null ? "" : r.productName(), r.unitCode(),
                        quantity(r.soldQuantity()), quantity(r.returnedQuantity()), quantity(r.netQuantity()), money(r.salesAmount()),
                        money(r.refundAmount()), money(r.netAmount()));
            }
            row(csv, "TỔNG CỘNG", "", "", "", "", "", money(report.totals().salesAmount()), money(report.totals().refundAmount()),
                    money(report.totals().netAmount()));
            row(csv, "Tiền hoàn chưa phân bổ theo sản phẩm", money(report.unallocatedRefundAmount()));
        }
        return new ExportFile(export.fileName(), csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    private SnapshotRow requireSnapshot(UUID tenantId, UUID snapshotId) {
        return store.findSnapshot(tenantId, snapshotId).orElseThrow(() -> DomainException.notFound("SNAPSHOT_NOT_FOUND", "Không tìm thấy snapshot báo cáo."));
    }

    private ExportRow requireExport(UUID tenantId, UUID exportId) {
        return store.findExport(tenantId, exportId).orElseThrow(() -> DomainException.notFound("EXPORT_NOT_FOUND", "Không tìm thấy tệp xuất."));
    }

    private SnapshotView toView(SnapshotRow s) {
        Object result = "TIME".equals(s.reportType())
                ? objectMapper.readValue(s.resultData(), RevenueReport.class)
                : objectMapper.readValue(s.resultData(), ProductReport.class);
        return new SnapshotView(s.snapshotId(), s.reportType(), s.startDate(), s.endDate(), s.timeZone(), s.currency().trim(), s.dataVersion(),
                s.dataUpdatedAt(), s.syncStatus(), s.createdAt(), s.expiresAt(), result);
    }

    private static ExportView toView(ExportRow e) {
        return new ExportView(e.exportId(), e.snapshotId(), e.status(), e.fileFormat(), e.fileName(), e.errorMessage(), e.completedAt(), e.createdAt());
    }

    /** report_sync_state knows SYNCING and NO_DATA too; a snapshot only distinguishes READY / PARTIAL / ERROR. */
    static String snapshotSyncStatus(String syncStatus) {
        return switch (syncStatus == null ? "" : syncStatus) {
            case "READY", "NO_DATA" -> "READY";
            case "ERROR" -> "ERROR";
            default -> "PARTIAL";
        };
    }

    private static void row(StringBuilder csv, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                csv.append(',');
            }
            csv.append(quote(cells[i]));
        }
        csv.append("\r\n");
    }

    private static String quote(String cell) {
        String value = cell == null ? "" : cell;
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private static String money(BigDecimal value) {
        return value == null ? "0" : value.setScale(0, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private static String quantity(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }
}
