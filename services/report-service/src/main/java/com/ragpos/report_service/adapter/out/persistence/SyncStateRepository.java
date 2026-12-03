package com.ragpos.report_service.adapter.out.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** report_sync_state (one row per tenant) and reconciliation_runs. */
@Repository
public class SyncStateRepository {

    public record SyncState(UUID tenantId, String timeZone, String currency, long dataVersion, String syncStatus, String safeSourceCursors,
                            Instant lastDataAppliedAt, Instant lastSuccessfulReconcileAt) {
    }

    private static final RowMapper<SyncState> ROW = (rs, i) -> new SyncState(rs.getObject("tenant_id", UUID.class), rs.getString("time_zone"),
            rs.getString("currency"), rs.getLong("data_version"), rs.getString("sync_status"), rs.getString("cursors"),
            instant(rs.getObject("last_data_applied_at", OffsetDateTime.class)), instant(rs.getObject("last_successful_reconcile_at", OffsetDateTime.class)));

    private static final String SELECT = "SELECT tenant_id, time_zone, currency, data_version, sync_status, safe_source_cursors::text AS cursors, last_data_applied_at, last_successful_reconcile_at FROM report_sync_state";

    private final JdbcTemplate jdbc;

    public SyncStateRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<SyncState> find(UUID tenantId) {
        return jdbc.query(SELECT + " WHERE tenant_id = ?", ROW, tenantId).stream().findFirst();
    }

    /** Locks the tenant's row: every applied event bumps data_version under this lock. */
    public Optional<SyncState> lock(UUID tenantId) {
        return jdbc.query(SELECT + " WHERE tenant_id = ? FOR UPDATE", ROW, tenantId).stream().findFirst();
    }

    public List<SyncState> all() {
        return jdbc.query(SELECT + " ORDER BY tenant_id", ROW);
    }

    public void insert(UUID tenantId, String timeZone, String currency) {
        jdbc.update("""
                INSERT INTO report_sync_state (tenant_id, time_zone, currency, data_version, sync_status)
                VALUES (?, ?, ?, 0, 'SYNCING')
                ON CONFLICT (tenant_id) DO NOTHING
                """, tenantId, timeZone, currency);
    }

    public long bumpVersion(UUID tenantId) {
        Long version = jdbc.queryForObject("""
                UPDATE report_sync_state
                SET data_version = data_version + 1, last_data_applied_at = now(), updated_at = now()
                WHERE tenant_id = ?
                RETURNING data_version
                """, Long.class, tenantId);
        return version == null ? 0 : version;
    }

    public UUID startRun(UUID tenantId, String fromCursors) {
        UUID runId = UUID.randomUUID();
        jdbc.update("INSERT INTO reconciliation_runs (run_id, tenant_id, status, from_cursors, started_at) VALUES (?, ?, 'RUNNING', ?::jsonb, now())",
                runId, tenantId, fromCursors);
        return runId;
    }

    public void finishRun(UUID runId, String status, String safeToCursors, int addedOrders, int addedRefunds, int unresolved, String errorDetails) {
        jdbc.update("""
                UPDATE reconciliation_runs
                SET status = ?, safe_to_cursors = ?::jsonb, added_order_count = ?, added_refund_count = ?, unresolved_count = ?,
                    error_details = ?::jsonb, finished_at = now()
                WHERE run_id = ?
                """, status, safeToCursors, addedOrders, addedRefunds, unresolved, errorDetails, runId);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    public void afterRun(UUID tenantId, UUID runId, String syncStatus, String safeCursors, boolean successful) {
        jdbc.update("""
                UPDATE report_sync_state
                SET sync_status = ?, safe_source_cursors = coalesce(?::jsonb, safe_source_cursors), last_run_id = ?,
                    last_successful_reconcile_at = CASE WHEN ? THEN now() ELSE last_successful_reconcile_at END, updated_at = now()
                WHERE tenant_id = ?
                """, syncStatus, safeCursors, runId, successful, tenantId);
    }
}
