package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.OperationLookupStore;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class AuthorizingOperationLookupStore implements OperationLookupStore {

	private final JdbcClient jdbc;

	public AuthorizingOperationLookupStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public Optional<OperationStatusView> findPublicByKey(
			UUID tenantId,
			String rawOperationType,
			String requestKey,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions) {
		InventoryOperationType opType = InventoryOperationType.fromCode(rawOperationType);
		String normalizedKey = OperationRequestSupport.normalizeRequestKey(requestKey);
		if (!opType.isPublicLookupAllowed()) {
			throw InventoryException.forbidden(
					"FORBIDDEN", "Không được phép tra cứu thao tác nội bộ qua API công khai.");
		}
		Set<String> perms = permissions == null ? Set.of() : permissions;
		boolean allowed = switch (opType) {
			case CONFIRM_RETURN_RECEIPT, REPORT_RETURN_DISCREPANCY -> perms.contains("inventory.return.receive");
            case STOCK_IN -> perms.contains("inventory.stock_in");
			case STOCK_OUT -> perms.contains("inventory.stock_out");
			case COMPENSATE_STOCK -> isOwner;
			case UPDATE_THRESHOLD -> isOwner && perms.contains("inventory.threshold.manage");
			case OPEN_COUNT_SESSION, EXTEND_COUNT_SESSION, SUBMIT_COUNT, WITHDRAW_ADJUSTMENT -> perms.contains("inventory.count");
			case CANCEL_COUNT_SESSION -> isOwner || perms.contains("inventory.count");
			case APPROVE_ADJUSTMENT, REJECT_ADJUSTMENT -> isOwner && perms.contains("inventory.adjust.approve");
			case RECHECK_RESERVATION -> isOwner;
			default -> false;
		};
		if (!allowed) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền tra cứu thao tác kho này.");
		}

		return jdbc.sql("""
				SELECT actor_user_id,
				       status,
				       CASE operation_type
				           WHEN 'RETURN_IN' THEN result_data ->> 'receiptId'
                           WHEN 'CONFIRM_RETURN_RECEIPT' THEN result_data ->> 'receiptId'
                           WHEN 'REPORT_RETURN_DISCREPANCY' THEN result_data ->> 'incidentId'
                           WHEN 'STOCK_IN' THEN COALESCE(result_data ->> 'resourceId', result_data ->> 'voucherId')
				           WHEN 'STOCK_OUT' THEN COALESCE(result_data ->> 'resourceId', result_data ->> 'voucherId')
				           WHEN 'COMPENSATE_STOCK' THEN COALESCE(
				               result_data ->> 'resourceId',
				               result_data ->> 'compensationTransactionId',
				               result_data ->> 'transactionId')
				           WHEN 'UPDATE_THRESHOLD' THEN COALESCE(result_data ->> 'resourceId', result_data ->> 'productId')
				           WHEN 'OPEN_COUNT_SESSION' THEN COALESCE(result_data ->> 'sessionId', result_data ->> 'resourceId')
				           WHEN 'EXTEND_COUNT_SESSION' THEN COALESCE(result_data ->> 'sessionId', result_data ->> 'resourceId')
				           WHEN 'CANCEL_COUNT_SESSION' THEN COALESCE(result_data ->> 'sessionId', result_data ->> 'resourceId')
				           WHEN 'SUBMIT_COUNT' THEN COALESCE(result_data ->> 'countId', result_data ->> 'resourceId')
				           WHEN 'APPROVE_ADJUSTMENT' THEN COALESCE(result_data ->> 'adjustmentId', result_data ->> 'resourceId')
				           WHEN 'REJECT_ADJUSTMENT' THEN COALESCE(result_data ->> 'adjustmentId', result_data ->> 'resourceId')
				           WHEN 'WITHDRAW_ADJUSTMENT' THEN COALESCE(result_data ->> 'adjustmentId', result_data ->> 'resourceId')
				           WHEN 'RECHECK_RESERVATION' THEN COALESCE(
				               result_data ->> 'reconciliationId',
				               result_data ->> 'reservationId',
				               result_data ->> 'resourceId')
				           ELSE NULL
				       END AS resource_id,
				       result_data ->> 'voucherCode' AS resource_code,
				       result_data ->> 'errorCode' AS error_code,
				       result_data ->> 'rejectionClass' AS rejection_class,
				       error_message,
				       updated_at
				FROM operation_requests
				WHERE tenant_id = :tenantId
				  AND (operation_type = :opType OR (:opType='CONFIRM_RETURN_RECEIPT' AND operation_type='RETURN_IN'))
                  AND request_key = :requestKey ORDER BY (operation_type=:opType) DESC LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("opType", opType.name())
				.param("requestKey", normalizedKey)
				.query((rs, rowNum) -> {
					UUID rowActor = rs.getObject("actor_user_id", UUID.class);
					if (!isOwner && (rowActor == null || !rowActor.equals(actorUserId))) {
						return (OperationStatusView) null;
					}
					String rawResId = rs.getString("resource_id");
					UUID resId = parseUuidOrNull(rawResId);
					String dbStatus = rs.getString("status");
					String effectiveStatus = dbStatus;
					String errorCode = rs.getString("error_code");
					String rejectionClass = rs.getString("rejection_class");
					String errorMessage = rs.getString("error_message");
					if ("SUCCEEDED".equals(dbStatus) && resId == null) {
						// D9-02: Missing target resource evidence on a SUCCEEDED row must not be treated as confirmed.
						effectiveStatus = "NEEDS_RECONCILIATION";
						errorCode = "MISSING_OPERATION_EVIDENCE";
						rejectionClass = "TRANSIENT_OR_UNCERTAIN";
						errorMessage = "Thao tác thiếu mã tài nguyên đích hợp lệ, cần đối chiếu trước khi thử lại.";
					}
					Timestamp ts = rs.getTimestamp("updated_at");
					return new OperationStatusView(
							opType.name(),
							normalizedKey,
							effectiveStatus,
							resId,
							rs.getString("resource_code"),
							errorCode,
							rejectionClass,
							errorMessage,
							ts == null ? null : ts.toInstant());
				})
				.optional()
				.filter(java.util.Objects::nonNull);
	}

	private static UUID parseUuidOrNull(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			return UUID.fromString(raw.trim());
		} catch (IllegalArgumentException ex) {
			return null;
		}
	}

	@Override
	public InternalOperationView findInternalInitialStockOp(UUID tenantId, String operationType, String requestKey) {
		if (tenantId == null) {
			throw InventoryException.badRequest("TENANT_REQUIRED", "Thiếu mã hộ kinh doanh.");
		}
		InventoryOperationType opType = InventoryOperationType.fromCode(operationType);
		if (opType != InventoryOperationType.INIT_ZERO_BALANCE && opType != InventoryOperationType.INITIAL_STOCK) {
			throw InventoryException.forbidden("FORBIDDEN", "Endpoint chỉ cho phép tra cứu thao tác tồn ban đầu.");
		}
		String normalizedKey = OperationRequestSupport.normalizeRequestKey(requestKey);

		return jdbc.sql("""
				SELECT status,
				       COALESCE(result_data ->> 'resourceId', result_data ->> 'voucherId', result_data ->> 'productId') AS resource_id,
				       result_data ->> 'voucherId' AS voucher_id,
				       result_data ->> 'productId' AS product_id,
				       (result_data ->> 'isInitialStock')::boolean AS is_initial_stock,
				       result_data ->> 'errorCode' AS error_code,
				       result_data ->> 'rejectionClass' AS rejection_class,
				       error_message,
				       updated_at
				FROM operation_requests
				WHERE tenant_id = :tenantId
				  AND (operation_type = :opType OR (:opType='CONFIRM_RETURN_RECEIPT' AND operation_type='RETURN_IN'))
                  AND request_key = :requestKey ORDER BY (operation_type=:opType) DESC LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("opType", opType.name())
				.param("requestKey", normalizedKey)
				.query((rs, rowNum) -> {
					UUID resId = parseUuid(rs.getString("resource_id"));
					UUID voucherId = parseUuid(rs.getString("voucher_id"));
					UUID productId = parseUuid(rs.getString("product_id"));
					Boolean initStock = rs.getObject("is_initial_stock", Boolean.class);
					Timestamp ts = rs.getTimestamp("updated_at");
					Instant updatedAt = ts == null ? null : ts.toInstant();
					return new InternalOperationView(
							opType.name(), normalizedKey, rs.getString("status"),
							resId, voucherId, tenantId, productId, initStock,
							rs.getString("error_code"), rs.getString("rejection_class"),
							rs.getString("error_message"), updatedAt);
				})
				.optional()
				.orElseGet(() -> InternalOperationView.notFound(opType.name(), normalizedKey, tenantId));
	}

	@Override
	public InternalOrderOperationView findInternalOrderOp(UUID tenantId, String operationType, String requestKey) {
		if (tenantId == null) {
			throw InventoryException.badRequest("TENANT_REQUIRED", "Thiếu mã hộ kinh doanh.");
		}
		InventoryOperationType opType = InventoryOperationType.fromCode(operationType);
		if (opType != InventoryOperationType.RESERVE_ORDER
				&& opType != InventoryOperationType.RELEASE_RESERVATION
				&& opType != InventoryOperationType.ISSUE_ORDER) {
			throw InventoryException.forbidden("FORBIDDEN", "Endpoint chỉ cho phép order-service tra cứu thao tác giữ/nhả/xuất đơn hàng.");
		}
		String normalizedKey = OperationRequestSupport.normalizeRequestKey(requestKey);

		return jdbc.sql("""
				SELECT status,
				       COALESCE(
				           result_data ->> 'stockOperationId',
				           result_data ->> 'reservationId',
				           result_data ->> 'resourceId'
				       ) AS resource_id,
				       result_data ->> 'reservationId' AS reservation_id,
				       result_data ->> 'orderId' AS order_id,
				       result_data ->> 'errorCode' AS error_code,
				       result_data ->> 'rejectionClass' AS rejection_class,
				       error_message,
				       updated_at
				FROM operation_requests
				WHERE tenant_id = :tenantId
				  AND (operation_type = :opType OR (:opType='CONFIRM_RETURN_RECEIPT' AND operation_type='RETURN_IN'))
                  AND request_key = :requestKey ORDER BY (operation_type=:opType) DESC LIMIT 1
				""")
				.param("tenantId", tenantId)
				.param("opType", opType.name())
				.param("requestKey", normalizedKey)
				.query((rs, rowNum) -> {
					UUID resId = parseUuidOrNull(rs.getString("resource_id"));
					UUID reservationId = parseUuidOrNull(rs.getString("reservation_id"));
					UUID orderId = parseUuidOrNull(rs.getString("order_id"));
					Timestamp ts = rs.getTimestamp("updated_at");
					Instant updatedAt = ts == null ? null : ts.toInstant();
					return new InternalOrderOperationView(
							opType.name(), normalizedKey, rs.getString("status"),
							resId, reservationId, orderId, tenantId,
							rs.getString("error_code"), rs.getString("rejection_class"),
							rs.getString("error_message"), updatedAt);
				})
				.optional()
				.orElseGet(() -> InternalOrderOperationView.notFound(opType.name(), normalizedKey, tenantId));
	}

	private static UUID parseUuid(String raw) {
		return raw == null || raw.isBlank() ? null : UUID.fromString(raw);
	}
}
