package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.StockCountQueryStore;
import com.ragpos.inventory_service.domain.service.StockCountPolicy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * JDBC query repository for stock count sessions, adjustment requests, and internal POS count status (Plan 04 Task 6).
 */
@Repository
public class JdbcStockCountQueryStore implements StockCountQueryStore {

	private static final String SESSION_SELECT = """
			SELECT s.session_id,
			       s.product_id,
			       s.status,
			       s.opened_at,
			       s.expires_at,
			       s.extension_count,
			       s.counted_by,
			       s.recount_of_adjustment_id,
			       s.recount_of_count_id,
			       s.source_incident_id,
			       s.closed_at,
			       s.cancel_reason,
			       s.cancelled_by,
			       CASE WHEN s.status = 'COMPLETED' THEN sc.count_id ELSE NULL END AS count_id,
			       CASE WHEN s.status = 'COMPLETED' THEN sc.system_quantity ELSE NULL END AS system_quantity,
			       CASE WHEN s.status = 'COMPLETED' THEN sc.actual_quantity ELSE NULL END AS actual_quantity,
			       CASE WHEN s.status = 'COMPLETED' THEN sc.delta_quantity ELSE NULL END AS delta_quantity,
			       CASE WHEN s.status = 'COMPLETED' THEN sc.reason_code ELSE NULL END AS reason_code,
			       CASE WHEN s.status = 'COMPLETED' THEN sc.note ELSE NULL END AS note,
			       CASE WHEN s.status = 'COMPLETED' THEN sc.counted_at ELSE NULL END AS counted_at,
			       CASE WHEN s.status = 'COMPLETED' THEN adj.adjustment_id ELSE NULL END AS adjustment_id,
			       CASE WHEN s.status = 'COMPLETED' THEN adj.status ELSE NULL END AS adjustment_status
			FROM stock_count_sessions s
			LEFT JOIN stock_counts sc
			  ON s.status = 'COMPLETED'
			 AND sc.tenant_id = s.tenant_id
			 AND sc.product_id = s.product_id
			 AND sc.count_session_id = s.session_id
			LEFT JOIN stock_adjustment_requests adj
			  ON adj.tenant_id = sc.tenant_id
			 AND adj.count_id = sc.count_id
			""";

	private static final String ADJUSTMENT_SELECT = """
			SELECT r.adjustment_id,
			       r.count_id,
			       sc.count_session_id AS session_id,
			       r.product_id,
			       r.status,
			       r.requested_by,
			       r.decided_by,
			       r.decision_reason,
			       r.withdraw_reason,
			       st.transaction_id AS approved_ledger_tx_id,
			       r.decided_at,
			       r.withdrawn_at,
			       r.created_at,
			       sc.system_quantity,
			       sc.actual_quantity,
			       sc.delta_quantity,
			       sc.reason_code,
			       sc.note,
			       sc.counted_at,
			       sc.recount_of_adjustment_id,
			       sc.recount_of_count_id,
			       sc.source_incident_id,
			       bal.on_hand_quantity AS current_on_hand,
			       bal.reserved_quantity AS current_reserved
			FROM stock_adjustment_requests r
			JOIN stock_counts sc
			  ON sc.tenant_id = r.tenant_id
			 AND sc.count_id = r.count_id
			LEFT JOIN stock_transactions st
			  ON st.tenant_id = r.tenant_id
			 AND st.adjustment_id = r.adjustment_id
			 AND st.movement_type = 'ADJUSTMENT'
			LEFT JOIN inventory_balances bal
			  ON bal.tenant_id = r.tenant_id
			 AND bal.product_id = r.product_id
			""";

	private final JdbcClient jdbc;
	private final Clock clock;

	@Autowired
	public JdbcStockCountQueryStore(JdbcClient jdbc, ObjectProvider<Clock> clockProvider) {
		this(jdbc, clockProvider.getIfAvailable(Clock::systemUTC));
	}

	public JdbcStockCountQueryStore(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	@Override
	public Optional<CountSessionRow> findSessionById(UUID tenantId, UUID sessionId) {
		return jdbc.sql(SESSION_SELECT + " WHERE s.tenant_id = :tenantId AND s.session_id = :sessionId")
				.param("tenantId", tenantId)
				.param("sessionId", sessionId)
				.query(JdbcStockCountQueryStore::mapSession)
				.optional();
	}

	@Override
	public PagedSessionsResult searchSessions(SessionFilter filter) {
		int safePage = Math.max(0, filter.page());
		int safeSize = filter.size() <= 0 ? 20 : Math.min(filter.size(), 100);

		StringBuilder where = new StringBuilder(" WHERE s.tenant_id = ?");
		List<Object> params = new ArrayList<>();
		params.add(filter.tenantId());
		if (filter.countedBy() != null) {
			where.append(" AND s.counted_by = ?");
			params.add(filter.countedBy());
		}
		if (filter.productId() != null) {
			where.append(" AND s.product_id = ?");
			params.add(filter.productId());
		}
		if (filter.status() != null && !filter.status().isBlank()) {
			where.append(" AND s.status = ?");
			params.add(filter.status());
		}

		Long total = jdbc.sql("SELECT COUNT(*) FROM stock_count_sessions s" + where)
				.params(params)
				.query(Long.class)
				.single();
		long totalElements = total == null ? 0L : total;
		int totalPages = totalElements == 0 ? 0 : (int) ((totalElements + safeSize - 1) / safeSize);

		List<Object> pageParams = new ArrayList<>(params);
		pageParams.add(safeSize);
		pageParams.add((long) safePage * safeSize);

		List<CountSessionRow> items = jdbc.sql(SESSION_SELECT + where
						+ " ORDER BY s.opened_at DESC, s.session_id DESC LIMIT ? OFFSET ?")
				.params(pageParams)
				.query(JdbcStockCountQueryStore::mapSession)
				.list();

		return new PagedSessionsResult(items, safePage, safeSize, totalElements, totalPages);
	}

	@Override
	public Optional<AdjustmentRow> findAdjustmentById(UUID tenantId, UUID adjustmentId) {
		return jdbc.sql(ADJUSTMENT_SELECT + " WHERE r.tenant_id = :tenantId AND r.adjustment_id = :adjustmentId")
				.param("tenantId", tenantId)
				.param("adjustmentId", adjustmentId)
				.query(JdbcStockCountQueryStore::mapAdjustment)
				.optional();
	}

	@Override
	public PagedAdjustmentsResult searchAdjustments(AdjustmentFilter filter) {
		int safePage = Math.max(0, filter.page());
		int safeSize = filter.size() <= 0 ? 20 : Math.min(filter.size(), 100);

		StringBuilder where = new StringBuilder(" WHERE r.tenant_id = ?");
		List<Object> params = new ArrayList<>();
		params.add(filter.tenantId());
		if (filter.requestedBy() != null) {
			where.append(" AND r.requested_by = ?");
			params.add(filter.requestedBy());
		}
		if (filter.productId() != null) {
			where.append(" AND r.product_id = ?");
			params.add(filter.productId());
		}
		if (filter.status() != null && !filter.status().isBlank()) {
			where.append(" AND r.status = ?");
			params.add(filter.status());
		}

		Long total = jdbc.sql("SELECT COUNT(*) FROM stock_adjustment_requests r" + where)
				.params(params)
				.query(Long.class)
				.single();
		long totalElements = total == null ? 0L : total;
		int totalPages = totalElements == 0 ? 0 : (int) ((totalElements + safeSize - 1) / safeSize);

		List<Object> pageParams = new ArrayList<>(params);
		pageParams.add(safeSize);
		pageParams.add((long) safePage * safeSize);

		List<AdjustmentRow> items = jdbc.sql(ADJUSTMENT_SELECT + where
						+ " ORDER BY r.created_at DESC, r.adjustment_id DESC LIMIT ? OFFSET ?")
				.params(pageParams)
				.query(JdbcStockCountQueryStore::mapAdjustment)
				.list();

		return new PagedAdjustmentsResult(items, safePage, safeSize, totalElements, totalPages);
	}

	@Override
	public Map<UUID, Instant> findActiveCountExpiries(UUID tenantId, Collection<UUID> productIds) {
		if (tenantId == null || productIds == null || productIds.isEmpty()) {
			return Map.of();
		}
		List<UUID> unique = productIds.stream().filter(Objects::nonNull).distinct().toList();
		if (unique.isEmpty()) {
			return Map.of();
		}
		Map<UUID, Instant> result = new LinkedHashMap<>();
		Timestamp nowTs = Timestamp.from(clock.instant());
		for (int from = 0; from < unique.size(); from += 500) {
			List<UUID> chunk = unique.subList(from, Math.min(unique.size(), from + 500));
			String placeholders = String.join(", ", Collections.nCopies(chunk.size(), "?"));
			String sql = """
					SELECT product_id, expires_at
					FROM stock_count_sessions
					WHERE tenant_id = ?
					  AND status = 'OPEN'
					  AND expires_at > ?
					  AND product_id IN (%s)
					""".formatted(placeholders);
			List<Object> params = new ArrayList<>(2 + chunk.size());
			params.add(tenantId);
			params.add(nowTs);
			params.addAll(chunk);
			jdbc.sql(sql)
					.params(params)
					.query((rs) -> {
						result.put(
								rs.getObject("product_id", UUID.class),
								rs.getTimestamp("expires_at").toInstant());
					});
		}
		return Collections.unmodifiableMap(result);
	}

	private static CountSessionRow mapSession(ResultSet rs, int rowNum) throws SQLException {
		return new CountSessionRow(
				rs.getObject("session_id", UUID.class),
				rs.getObject("product_id", UUID.class),
				rs.getString("status"),
				rs.getTimestamp("opened_at").toInstant(),
				rs.getTimestamp("expires_at").toInstant(),
				rs.getInt("extension_count"),
				StockCountPolicy.MAX_EXTENSIONS,
				rs.getObject("counted_by", UUID.class),
				rs.getObject("recount_of_adjustment_id", UUID.class),
				rs.getObject("recount_of_count_id", UUID.class),
				rs.getObject("source_incident_id", UUID.class),
				toInstant(rs.getTimestamp("closed_at")),
				rs.getString("cancel_reason"),
				rs.getObject("cancelled_by", UUID.class),
				rs.getObject("count_id", UUID.class),
				rs.getBigDecimal("system_quantity"),
				rs.getBigDecimal("actual_quantity"),
				rs.getBigDecimal("delta_quantity"),
				rs.getString("reason_code"),
				rs.getString("note"),
				toInstant(rs.getTimestamp("counted_at")),
				rs.getObject("adjustment_id", UUID.class),
				rs.getString("adjustment_status"));
	}

	private static AdjustmentRow mapAdjustment(ResultSet rs, int rowNum) throws SQLException {
		return new AdjustmentRow(
				rs.getObject("adjustment_id", UUID.class),
				rs.getObject("count_id", UUID.class),
				rs.getObject("session_id", UUID.class),
				rs.getObject("product_id", UUID.class),
				rs.getString("status"),
				rs.getObject("requested_by", UUID.class),
				rs.getObject("decided_by", UUID.class),
				rs.getString("decision_reason"),
				rs.getString("withdraw_reason"),
				rs.getObject("approved_ledger_tx_id", UUID.class),
				toInstant(rs.getTimestamp("decided_at")),
				toInstant(rs.getTimestamp("withdrawn_at")),
				rs.getTimestamp("created_at").toInstant(),
				rs.getBigDecimal("system_quantity"),
				rs.getBigDecimal("actual_quantity"),
				rs.getBigDecimal("delta_quantity"),
				rs.getString("reason_code"),
				rs.getString("note"),
				rs.getTimestamp("counted_at").toInstant(),
				rs.getObject("recount_of_adjustment_id", UUID.class),
				rs.getObject("recount_of_count_id", UUID.class),
				rs.getObject("source_incident_id", UUID.class),
				rs.getBigDecimal("current_on_hand"),
				rs.getBigDecimal("current_reserved"));
	}

	private static Instant toInstant(Timestamp ts) {
		return ts == null ? null : ts.toInstant();
	}
}
