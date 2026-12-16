package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.AlertStore;
import com.ragpos.inventory_service.domain.model.InventoryAlertType;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.StockOutReason;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcAlertStore implements AlertStore {

	private final JdbcClient jdbc;

	public JdbcAlertStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public UUID createDamageLossAlert(
			UUID tenantId,
			InventoryAlertType alertType,
			UUID voucherId,
			UUID sourceOperationId,
			UUID actorUserId,
			StockOutReason reasonCode,
			String summaryPayloadJson) {
		UUID refId = voucherId != null ? voucherId : sourceOperationId;
		String refType = voucherId != null ? "VOUCHER" : "OPERATION";
		String title = "Cảnh báo xuất hủy / hư hỏng / mất mát";

		Optional<UUID> inserted = jdbc.sql("""
				INSERT INTO inventory_alerts (
				    tenant_id, alert_type, reference_type, reference_id, title, payload,
				    voucher_id, source_operation_id, actor_user_id, reason_code, summary_payload, status
				)
				VALUES (
				    :tenantId, :alertType, :referenceType, :referenceId, :title, CAST(:payload AS JSONB),
				    :voucherId, :sourceOperationId, :actorUserId, :reasonCode, CAST(:summaryPayload AS JSONB), 'UNREAD'
				)
				ON CONFLICT DO NOTHING
				RETURNING alert_id
				""")
				.param("tenantId", tenantId)
				.param("alertType", alertType.name())
				.param("referenceType", refType)
				.param("referenceId", refId)
				.param("title", title)
				.param("payload", summaryPayloadJson)
				.param("voucherId", voucherId)
				.param("sourceOperationId", sourceOperationId)
				.param("actorUserId", actorUserId)
				.param("reasonCode", reasonCode.name())
				.param("summaryPayload", summaryPayloadJson)
				.query(UUID.class)
				.optional();

		if (inserted.isPresent()) {
			return inserted.get();
		}
		return jdbc.sql("""
				SELECT alert_id
				FROM inventory_alerts
				WHERE tenant_id = :tenantId
				  AND alert_type = :alertType
				  AND (source_operation_id = :sourceOperationId OR reference_id = :referenceId)
				LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("alertType", alertType.name())
				.param("sourceOperationId", sourceOperationId)
				.param("referenceId", refId)
				.query(UUID.class)
				.single();
	}

	@Override
	public AlertFeedResult findAlerts(UUID tenantId, Boolean unacknowledgedOnly, String statusFilter, int page, int size) {
		int safePage = Math.max(0, page);
		int safeSize = size <= 0 ? 50 : Math.min(size, 100);
		String normalizedStatus = statusFilter == null || statusFilter.isBlank() ? null : statusFilter.trim().toUpperCase();
		if (normalizedStatus != null && !List.of("UNREAD", "READ", "ACKNOWLEDGED").contains(normalizedStatus)) {
			throw InventoryException.badRequest("INVALID_ALERT_STATUS", "Trạng thái cảnh báo không hợp lệ.");
		}

		StringBuilder where = new StringBuilder(" WHERE tenant_id = :tenantId ");
		if (Boolean.TRUE.equals(unacknowledgedOnly)) {
			where.append(" AND acknowledged_at IS NULL ");
		} else if (Boolean.FALSE.equals(unacknowledgedOnly)) {
			where.append(" AND acknowledged_at IS NOT NULL ");
		}
		if (normalizedStatus != null) {
			where.append(" AND status = :status ");
		}

		JdbcClient.StatementSpec countSpec = jdbc.sql("SELECT count(*) FROM inventory_alerts " + where)
				.param("tenantId", tenantId);
		if (normalizedStatus != null) {
			countSpec = countSpec.param("status", normalizedStatus);
		}
		Long totalObj = countSpec.query(Long.class).single();
		long total = totalObj == null ? 0L : totalObj;
		int totalPages = total == 0 ? 0 : (int) ((total + safeSize - 1) / safeSize);

		String sql = """
				SELECT alert_id, alert_type, reference_type, reference_id, title,
				       voucher_id, actor_user_id, reason_code,
				       COALESCE(payload, summary_payload)::text AS summary_payload,
				       status, COALESCE(acknowledged_at, read_at) AS acknowledged_at,
				       COALESCE(acknowledged_by, read_by) AS acknowledged_by, created_at
				FROM inventory_alerts
				""" + where + """
				ORDER BY created_at DESC, alert_id DESC
				LIMIT :limit OFFSET :offset
				""";

		JdbcClient.StatementSpec spec = jdbc.sql(sql)
				.param("tenantId", tenantId)
				.param("limit", safeSize)
				.param("offset", safePage * safeSize);
		if (normalizedStatus != null) {
			spec = spec.param("status", normalizedStatus);
		}
		List<AlertView> items = spec.query(JdbcAlertStore::mapAlert).list();

		Long unackCount = jdbc.sql("""
				SELECT count(*)
				FROM inventory_alerts
				WHERE tenant_id = :tenantId AND acknowledged_at IS NULL
				""")
				.param("tenantId", tenantId)
				.query(Long.class)
				.single();
		long countVal = unackCount == null ? 0L : unackCount;

		return new AlertFeedResult(items, countVal, countVal, safePage, safeSize, total, totalPages);
	}

	@Override
	@Transactional
	public AlertView acknowledgeAlert(UUID tenantId, UUID alertId, UUID ownerUserId) {
		return jdbc.sql("""
				UPDATE inventory_alerts
				SET status = 'ACKNOWLEDGED',
				    acknowledged_at = COALESCE(acknowledged_at, now()),
				    acknowledged_by = COALESCE(acknowledged_by, :ownerUserId),
				    read_at = COALESCE(read_at, acknowledged_at, now()),
				    read_by = COALESCE(read_by, acknowledged_by, :ownerUserId)
				WHERE tenant_id = :tenantId AND alert_id = :alertId
				RETURNING alert_id, alert_type, reference_type, reference_id, title,
				          voucher_id, actor_user_id, reason_code,
				          COALESCE(payload, summary_payload)::text AS summary_payload,
				          status, acknowledged_at, acknowledged_by, created_at
				""")
				.param("ownerUserId", ownerUserId)
				.param("tenantId", tenantId)
				.param("alertId", alertId)
				.query(JdbcAlertStore::mapAlert)
				.optional()
				.orElseThrow(() -> InventoryException.notFound("ALERT_NOT_FOUND", "Không tìm thấy cảnh báo trong hộ kinh doanh."));
	}

	private static AlertView mapAlert(ResultSet rs, int rowNum) throws SQLException {
		Timestamp ackTs = rs.getTimestamp("acknowledged_at");
		Instant ackAt = ackTs == null ? null : ackTs.toInstant();
		return new AlertView(
				rs.getObject("alert_id", UUID.class),
				InventoryAlertType.valueOf(rs.getString("alert_type")),
				rs.getString("reference_type"),
				rs.getObject("reference_id", UUID.class),
				rs.getString("title"),
				rs.getObject("voucher_id", UUID.class),
				rs.getObject("actor_user_id", UUID.class),
				rs.getString("reason_code"),
				rs.getString("summary_payload"),
				rs.getString("status"),
				ackAt,
				rs.getObject("acknowledged_by", UUID.class),
				rs.getTimestamp("created_at").toInstant());
	}
}
