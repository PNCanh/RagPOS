package com.ragpos.report_service.adapter.out.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** report_snapshots (immutable, see the DB trigger) and report_exports. */
@Repository
public class SnapshotExportRepository {

    public record SnapshotRow(UUID snapshotId, UUID tenantId, String reportType, LocalDate startDate, LocalDate endDate, String timeZone,
                              String currency, String filters, long dataVersion, String resultData, Instant dataUpdatedAt, String syncStatus,
                              UUID createdBy, Instant expiresAt, Instant createdAt) {
    }

    public record ExportRow(UUID exportId, UUID tenantId, UUID snapshotId, String requestKey, UUID requestedBy, String status, String fileFormat,
                            String fileName, String storageReference, String errorMessage, Instant completedAt, Instant createdAt) {
    }

    private static final RowMapper<SnapshotRow> SNAPSHOT = (rs, i) -> new SnapshotRow(rs.getObject("snapshot_id", UUID.class),
            rs.getObject("tenant_id", UUID.class), rs.getString("report_type"), rs.getObject("start_date", LocalDate.class),
            rs.getObject("end_date", LocalDate.class), rs.getString("time_zone"), rs.getString("currency"), rs.getString("filters"),
            rs.getLong("data_version"), rs.getString("result_data"), instant(rs.getObject("data_updated_at", OffsetDateTime.class)),
            rs.getString("sync_status"), rs.getObject("created_by", UUID.class), instant(rs.getObject("expires_at", OffsetDateTime.class)),
            instant(rs.getObject("created_at", OffsetDateTime.class)));

    private static final RowMapper<ExportRow> EXPORT = (rs, i) -> new ExportRow(rs.getObject("export_id", UUID.class),
            rs.getObject("tenant_id", UUID.class), rs.getObject("snapshot_id", UUID.class), rs.getString("request_key"),
            rs.getObject("requested_by", UUID.class), rs.getString("status"), rs.getString("file_format"), rs.getString("file_name"),
            rs.getString("storage_reference"), rs.getString("error_message"), instant(rs.getObject("completed_at", OffsetDateTime.class)),
            instant(rs.getObject("created_at", OffsetDateTime.class)));

    private static final String SNAPSHOT_COLUMNS = "snapshot_id, tenant_id, report_type, start_date, end_date, time_zone, currency, filters::text AS filters, "
            + "data_version, result_data::text AS result_data, data_updated_at, sync_status, created_by, expires_at, created_at";

    private final JdbcTemplate jdbc;

    public SnapshotExportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertSnapshot(UUID snapshotId, UUID tenantId, String reportType, LocalDate startDate, LocalDate endDate, String timeZone,
                               String currency, String filters, long dataVersion, String resultData, Instant dataUpdatedAt, String syncStatus,
                               UUID createdBy, Instant expiresAt) {
        jdbc.update("""
                INSERT INTO report_snapshots (snapshot_id, tenant_id, report_type, start_date, end_date, time_zone, currency, filters, data_version,
                                              result_data, data_updated_at, sync_status, created_by, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?::jsonb, ?, ?, ?, ?)
                """, snapshotId, tenantId, reportType, startDate, endDate, timeZone, currency, filters, dataVersion, resultData,
                at(dataUpdatedAt), syncStatus, createdBy, at(expiresAt));
    }

    public Optional<SnapshotRow> findSnapshot(UUID tenantId, UUID snapshotId) {
        return jdbc.query("SELECT " + SNAPSHOT_COLUMNS + " FROM report_snapshots WHERE tenant_id = ? AND snapshot_id = ?", SNAPSHOT, tenantId, snapshotId)
                .stream().findFirst();
    }

    public Optional<ExportRow> findExportByKey(UUID tenantId, String requestKey) {
        return jdbc.query("SELECT * FROM report_exports WHERE tenant_id = ? AND request_key = ?", EXPORT, tenantId, requestKey).stream().findFirst();
    }

    public Optional<ExportRow> findExport(UUID tenantId, UUID exportId) {
        return jdbc.query("SELECT * FROM report_exports WHERE tenant_id = ? AND export_id = ?", EXPORT, tenantId, exportId).stream().findFirst();
    }

    public void insertExport(UUID exportId, UUID tenantId, UUID snapshotId, String requestKey, UUID requestedBy, String fileName, String storageReference) {
        jdbc.update("""
                INSERT INTO report_exports (export_id, tenant_id, snapshot_id, request_key, requested_by, status, file_format, file_name,
                                            storage_reference, completed_at)
                VALUES (?, ?, ?, ?, ?, 'READY', 'CSV', ?, ?, now())
                """, exportId, tenantId, snapshotId, requestKey, requestedBy, fileName, storageReference);
    }

    private static OffsetDateTime at(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
