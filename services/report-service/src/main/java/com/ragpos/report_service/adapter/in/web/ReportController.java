package com.ragpos.report_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.report_service.application.query.ReportViews.ExportView;
import com.ragpos.report_service.application.query.ReportViews.ProductReport;
import com.ragpos.report_service.application.query.ReportViews.RevenueReport;
import com.ragpos.report_service.application.query.ReportViews.SnapshotView;
import com.ragpos.report_service.application.service.ReportQueryService;
import com.ragpos.report_service.application.service.SnapshotExportService;
import com.ragpos.report_service.application.service.SnapshotExportService.ExportFile;
import com.ragpos.report_service.application.service.SnapshotExportService.SnapshotRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;

/** FR-REP03/04/05: revenue views, immutable snapshots and CSV exports. */
@RestController
@RequestMapping("/api/reports")
public class ReportController {

    public record CreateSnapshot(String reportType, @NotNull LocalDate from, @NotNull LocalDate to, String groupBy, String sort, UUID productId) {
    }

    public record CreateExport(@NotNull UUID snapshotId) {
    }

    private final ReportQueryService queries;
    private final SnapshotExportService snapshots;

    public ReportController(ReportQueryService queries, SnapshotExportService snapshots) {
        this.queries = queries;
        this.snapshots = snapshots;
    }

    @GetMapping("/revenue")
    @RequirePermission("report.view")
    public RevenueReport revenue(AuthenticatedPrincipal principal,
                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                 @RequestParam(defaultValue = "day") String groupBy) {
        return queries.revenue(principal.requireTenantId(), from, to, groupBy);
    }

    @GetMapping("/products")
    @RequirePermission("report.view")
    public ProductReport products(AuthenticatedPrincipal principal,
                                  @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                  @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                  @RequestParam(defaultValue = "revenue") String sort,
                                  @RequestParam(required = false) UUID productId) {
        return queries.products(principal.requireTenantId(), from, to, sort, productId);
    }

    @PostMapping("/snapshots")
    @RequirePermission("report.view")
    public ResponseEntity<SnapshotView> createSnapshot(AuthenticatedPrincipal principal, @Valid @RequestBody CreateSnapshot body) {
        SnapshotView view = snapshots.createSnapshot(principal.requireTenantId(), principal.userId(),
                new SnapshotRequest(body.reportType(), body.from(), body.to(), body.groupBy(), body.sort(), body.productId()));
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping("/snapshots/{snapshotId}")
    @RequirePermission("report.view")
    public SnapshotView getSnapshot(AuthenticatedPrincipal principal, @PathVariable UUID snapshotId) {
        return snapshots.getSnapshot(principal.requireTenantId(), snapshotId);
    }

    @PostMapping("/exports")
    @RequirePermission("report.export")
    public ResponseEntity<ExportView> createExport(AuthenticatedPrincipal principal, @Valid @RequestBody CreateExport body,
                                                   @RequestHeader(value = "Idempotency-Key", required = false) String requestKey) {
        ExportView view = snapshots.createExport(principal.requireTenantId(), principal.userId(), body.snapshotId(), requestKey);
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping("/exports/{exportId}")
    @RequirePermission("report.export")
    public ExportView getExport(AuthenticatedPrincipal principal, @PathVariable UUID exportId) {
        return snapshots.getExport(principal.requireTenantId(), exportId);
    }

    @GetMapping("/exports/{exportId}/file")
    @RequirePermission("report.export")
    public ResponseEntity<byte[]> exportFile(AuthenticatedPrincipal principal, @PathVariable UUID exportId) {
        ExportFile file = snapshots.exportFile(principal.requireTenantId(), exportId);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
                .body(file.content());
    }
}
