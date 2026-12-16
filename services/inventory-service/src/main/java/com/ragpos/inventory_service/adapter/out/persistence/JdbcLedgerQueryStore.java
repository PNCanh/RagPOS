package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.LedgerQueryStore;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcLedgerQueryStore implements LedgerQueryStore {

	private static final Set<String> ALLOWED_MOVEMENT_TYPES = Set.of(
			"STOCK_IN", "STOCK_OUT", "SALE_OUT", "RETURN_IN", "ADJUSTMENT");

	private final JdbcClient jdbc;

	public JdbcLedgerQueryStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public PagedLedgerResult findTransactions(LedgerFilter filter) {
		if (filter.from() != null && filter.to() != null && filter.from().isAfter(filter.to())) {
			throw InventoryException.badRequest(
					"INVALID_DATE_RANGE", "Khoảng thời gian tìm kiếm không hợp lệ.",
					Map.of("to", "Thời điểm kết thúc phải lớn hơn hoặc bằng thời điểm bắt đầu."));
		}

		String normalizedType = null;
		if (filter.movementType() != null && !filter.movementType().isBlank()) {
			normalizedType = filter.movementType().trim().toUpperCase();
			if (!ALLOWED_MOVEMENT_TYPES.contains(normalizedType)) {
				throw InventoryException.badRequest(
						"INVALID_MOVEMENT_TYPE", "Loại biến động kho không hợp lệ.",
						Map.of("movementType", "Loại biến động không được hỗ trợ."));
			}
		}

		int page = Math.max(0, filter.page());
		int size = Math.max(1, Math.min(filter.size(), 100));

		StringBuilder where = new StringBuilder(" WHERE t.tenant_id = :tenantId ");
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("tenantId", filter.tenantId());

		if (filter.productId() != null) {
			where.append(" AND t.product_id = :productId ");
			params.put("productId", filter.productId());
		}
		if (normalizedType != null) {
			where.append(" AND t.movement_type = :movementType ");
			params.put("movementType", normalizedType);
		}
		if (filter.actorUserId() != null) {
			where.append(" AND t.actor_user_id = :actorUserId ");
			params.put("actorUserId", filter.actorUserId());
		}
		if (filter.voucherId() != null) {
			where.append(" AND t.voucher_id = :voucherId ");
			params.put("voucherId", filter.voucherId());
		}
		if (filter.voucherCode() != null && !filter.voucherCode().isBlank()) {
			where.append(" AND v.voucher_code ILIKE :voucherCodeLike ");
			params.put("voucherCodeLike", "%" + filter.voucherCode().trim() + "%");
		}
		if (filter.orderId() != null) {
			where.append(" AND t.order_id = :orderId ");
			params.put("orderId", filter.orderId());
		}
		if (filter.from() != null) {
			where.append(" AND t.occurred_at >= :fromTs ");
			params.put("fromTs", Timestamp.from(filter.from()));
		}
		if (filter.to() != null) {
			where.append(" AND t.occurred_at <= :toTs ");
			params.put("toTs", Timestamp.from(filter.to()));
		}

		JdbcClient.StatementSpec countSpec = jdbc.sql("""
				SELECT count(*)
				FROM stock_transactions t
				LEFT JOIN stock_vouchers v ON v.tenant_id = t.tenant_id AND v.voucher_id = t.voucher_id
				""" + where);
		for (Map.Entry<String, Object> e : params.entrySet()) {
			countSpec = countSpec.param(e.getKey(), e.getValue());
		}
		Long totalObj = countSpec.query(Long.class).single();
		long total = totalObj == null ? 0L : totalObj;
		int totalPages = total == 0 ? 0 : (int) ((total + size - 1) / size);

		String selectSql = """
				SELECT t.transaction_id, t.tenant_id, t.product_id, t.movement_type, t.quantity_delta,
				       t.on_hand_before, t.on_hand_after, t.reserved_before, t.reserved_after,
				       b.unit_code, b.quantity_scale, t.voucher_id, v.voucher_code, v.voucher_type, v.source_name, v.note,
				       t.is_initial_stock, COALESCE(t.reason_code, t.reason) AS reason_code, t.reason_detail,
				       t.compensated_transaction_id, c.transaction_id AS compensated_by_tx_id,
				       COALESCE(t.order_id, t.adjustment_id, t.receipt_item_id) AS reference_id,
				       CASE
				           WHEN t.order_id IS NOT NULL THEN 'ORDER'
				           WHEN t.adjustment_id IS NOT NULL THEN 'ADJUSTMENT'
				           WHEN t.receipt_item_id IS NOT NULL THEN 'RETURN_RECEIPT_ITEM'
				           WHEN t.voucher_id IS NOT NULL THEN 'VOUCHER'
				           ELSE NULL
				       END AS reference_type,
				       t.actor_user_id, t.source_service, t.occurred_at
				FROM stock_transactions t
				JOIN inventory_balances b ON b.tenant_id = t.tenant_id AND b.product_id = t.product_id
				LEFT JOIN stock_vouchers v ON v.tenant_id = t.tenant_id AND v.voucher_id = t.voucher_id
				LEFT JOIN stock_transactions c ON c.tenant_id = t.tenant_id AND c.compensated_transaction_id = t.transaction_id
				""" + where + """
				ORDER BY t.occurred_at DESC, t.transaction_id DESC
				LIMIT :limit OFFSET :offset
				""";

		JdbcClient.StatementSpec selectSpec = jdbc.sql(selectSql);
		for (Map.Entry<String, Object> e : params.entrySet()) {
			selectSpec = selectSpec.param(e.getKey(), e.getValue());
		}
		List<LedgerTransactionRow> items = selectSpec
				.param("limit", size)
				.param("offset", page * size)
				.query(JdbcLedgerQueryStore::mapRow)
				.list();

		return new PagedLedgerResult(items, page, size, total, totalPages);
	}

	@Override
	public Optional<LedgerTransactionRow> findById(UUID tenantId, UUID transactionId) {
		return jdbc.sql("""
				SELECT t.transaction_id, t.tenant_id, t.product_id, t.movement_type, t.quantity_delta,
				       t.on_hand_before, t.on_hand_after, t.reserved_before, t.reserved_after,
				       b.unit_code, b.quantity_scale, t.voucher_id, v.voucher_code, v.voucher_type, v.source_name, v.note,
				       t.is_initial_stock, COALESCE(t.reason_code, t.reason) AS reason_code, t.reason_detail,
				       t.compensated_transaction_id, c.transaction_id AS compensated_by_tx_id,
				       COALESCE(t.order_id, t.adjustment_id, t.receipt_item_id) AS reference_id,
				       CASE
				           WHEN t.order_id IS NOT NULL THEN 'ORDER'
				           WHEN t.adjustment_id IS NOT NULL THEN 'ADJUSTMENT'
				           WHEN t.receipt_item_id IS NOT NULL THEN 'RETURN_RECEIPT_ITEM'
				           WHEN t.voucher_id IS NOT NULL THEN 'VOUCHER'
				           ELSE NULL
				       END AS reference_type,
				       t.actor_user_id, t.source_service, t.occurred_at
				FROM stock_transactions t
				JOIN inventory_balances b ON b.tenant_id = t.tenant_id AND b.product_id = t.product_id
				LEFT JOIN stock_vouchers v ON v.tenant_id = t.tenant_id AND v.voucher_id = t.voucher_id
				LEFT JOIN stock_transactions c ON c.tenant_id = t.tenant_id AND c.compensated_transaction_id = t.transaction_id
				WHERE t.tenant_id = :tenantId AND t.transaction_id = :txId
				""")
				.param("tenantId", tenantId)
				.param("txId", transactionId)
				.query(JdbcLedgerQueryStore::mapRow)
				.optional();
	}

	private static LedgerTransactionRow mapRow(ResultSet rs, int rowNum) throws SQLException {
		return new LedgerTransactionRow(
				rs.getObject("transaction_id", UUID.class),
				rs.getObject("tenant_id", UUID.class),
				rs.getObject("product_id", UUID.class),
				rs.getString("movement_type"),
				rs.getBigDecimal("quantity_delta"),
				rs.getBigDecimal("on_hand_before"),
				rs.getBigDecimal("on_hand_after"),
				rs.getBigDecimal("reserved_before"),
				rs.getBigDecimal("reserved_after"),
				rs.getString("unit_code"),
				rs.getInt("quantity_scale"),
				rs.getObject("voucher_id", UUID.class),
				rs.getString("voucher_code"),
				rs.getString("voucher_type"),
				rs.getString("source_name"),
				rs.getString("note"),
				rs.getBoolean("is_initial_stock"),
				rs.getString("reason_code"),
				rs.getString("reason_detail"),
				rs.getObject("compensated_transaction_id", UUID.class),
				rs.getObject("compensated_by_tx_id", UUID.class),
				rs.getObject("reference_id", UUID.class),
				rs.getString("reference_type"),
				rs.getObject("actor_user_id", UUID.class),
				rs.getString("source_service"),
				rs.getTimestamp("occurred_at").toInstant());
	}
}
