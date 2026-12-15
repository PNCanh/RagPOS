package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * PostgreSQL-backed idempotency claim/replay support using operation_requests (G3, G4, D2-03, D2-08A/B).
 */
@Component
public class OperationRequestSupport {

	public static final int MAX_REQUEST_KEY_LENGTH = 128;

	private final JdbcClient jdbc;

	public OperationRequestSupport(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public static String normalizeRequestKey(String rawKey) {
		if (rawKey == null || rawKey.trim().isEmpty()) {
			throw InventoryException.badRequest(
					"MISSING_IDEMPOTENCY_KEY",
					"Thiếu khóa chống lặp Idempotency-Key.",
					Map.of("Idempotency-Key", "Header Idempotency-Key là bắt buộc."));
		}
		String trimmed = rawKey.trim();
		if (trimmed.length() > MAX_REQUEST_KEY_LENGTH) {
			throw InventoryException.badRequest(
					"INVALID_IDEMPOTENCY_KEY",
					"Khóa chống lặp vượt quá 128 ký tự.",
					Map.of("Idempotency-Key", "Idempotency-Key tối đa 128 ký tự."));
		}
		return trimmed;
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public ClaimResult claimOrReplayUser(
			UUID tenantId,
			InventoryOperationType operationType,
			String rawRequestKey,
			String requestHash,
			UUID actorUserId,
			String sourceService,
			UUID initialResourceId) {
		requireActiveTransaction("OperationRequestSupport.claimOrReplayUser");
		if (tenantId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin hộ kinh doanh.");
		}
		if (actorUserId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người thực hiện thao tác.");
		}
		return claimInternal(tenantId, operationType, rawRequestKey, requestHash, actorUserId, sourceService, initialResourceId, false);
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public ClaimResult claimOrReplayService(
			UUID tenantId,
			InventoryOperationType operationType,
			String rawRequestKey,
			String requestHash,
			String verifiedSourceService,
			UUID initialResourceId) {
		requireActiveTransaction("OperationRequestSupport.claimOrReplayService");
		if (tenantId == null) {
			throw InventoryException.badRequest("TENANT_REQUIRED", "Thiếu mã hộ kinh doanh.");
		}
		if (verifiedSourceService == null || verifiedSourceService.isBlank()) {
			throw InventoryException.unauthorized("INVALID_INTERNAL_CREDENTIAL", "Thiếu danh tính dịch vụ.");
		}
		return claimInternal(tenantId, operationType, rawRequestKey, requestHash, null, verifiedSourceService, initialResourceId, true);
	}

	private ClaimResult claimInternal(
			UUID tenantId,
			InventoryOperationType operationType,
			String rawRequestKey,
			String requestHash,
			UUID actorUserId,
			String sourceService,
			UUID initialResourceId,
			boolean serviceOp) {
		String requestKey = normalizeRequestKey(rawRequestKey);
		String initialResultJson = initialResourceId == null
				? null
				: "{\"resourceId\":\"" + initialResourceId + "\",\"productId\":\"" + initialResourceId + "\"}";

		for (int attempt = 0; attempt < 2; attempt++) {
			Optional<UUID> inserted = tryInsertProcessing(
					tenantId, operationType.name(), requestKey, requestHash, actorUserId, sourceService, initialResultJson);
			if (inserted.isPresent()) {
				return new ClaimResult(true, inserted.get(), "PROCESSING", null);
			}

			Optional<ExistingOperation> existingOpt = findExisting(tenantId, operationType.name(), requestKey);
			if (existingOpt.isEmpty()) {
				continue;
			}
			ExistingOperation existing = existingOpt.get();
			if (serviceOp) {
				if (existing.actorUserId() != null || existing.sourceService() == null
						|| !existing.sourceService().equals(sourceService)) {
					throw InventoryException.forbidden(
							"INTERNAL_SERVICE_FORBIDDEN", "Khóa chống lặp không thuộc quyền truy cập của dịch vụ này.");
				}
			} else {
				if (existing.actorUserId() == null || !existing.actorUserId().equals(actorUserId)) {
					throw InventoryException.forbidden(
							"IDEMPOTENCY_ACTOR_MISMATCH",
							"Khóa chống lặp không thuộc quyền truy cập của người dùng hiện tại.");
				}
			}
			if (!existing.requestHash().equals(requestHash)) {
				throw InventoryException.idempotencyConflict(
						"Nội dung yêu cầu không khớp với thao tác gốc của khóa chống lặp này.");
			}

			return switch (existing.status()) {
				case "SUCCEEDED" -> new ClaimResult(false, existing.operationId(), existing.status(), existing.resultJson());
				case "PROCESSING", "NEEDS_RECONCILIATION" -> throw InventoryException.inProgress(
						"Thao tác với khóa chống lặp này đang được xử lý.");
				case "FAILED" -> throw InventoryException.conflict(
						"OPERATION_ALREADY_FAILED",
						"Thao tác trước đó với khóa này đã thất bại; hãy dùng khóa mới để thử lại.");
				default -> throw InventoryException.serviceUnavailable(
						"OPERATION_STATE_UNKNOWN", "Trạng thái thao tác không xác định.");
			};
		}

		throw InventoryException.inProgress("Không thể nhận khóa thao tác đồng thời, vui lòng thử lại.");
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void markSucceeded(UUID tenantId, UUID operationId, String resultJson) {
		requireActiveTransaction("OperationRequestSupport.markSucceeded");
		int updated = jdbc.sql("""
				UPDATE operation_requests
				SET status = 'SUCCEEDED',
				    result_data = CAST(:resultJson AS JSONB),
				    updated_at = now()
				WHERE tenant_id = :tenantId
				  AND operation_id = :operationId
				  AND status = 'PROCESSING'
				""")
				.param("tenantId", tenantId)
				.param("operationId", operationId)
				.param("resultJson", resultJson)
				.update();
		if (updated != 1) {
			throw new IllegalStateException(
					"Cannot mark operation " + operationId + " as SUCCEEDED: expected 1 PROCESSING row, updated " + updated);
		}
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void markFailed(UUID tenantId, UUID operationId, String errorMessage) {
		requireActiveTransaction("OperationRequestSupport.markFailed");
		int updated = jdbc.sql("""
				UPDATE operation_requests
				SET status = 'FAILED',
				    error_message = :errorMessage,
				    updated_at = now()
				WHERE tenant_id = :tenantId
				  AND operation_id = :operationId
				  AND status = 'PROCESSING'
				""")
				.param("tenantId", tenantId)
				.param("operationId", operationId)
				.param("errorMessage", errorMessage)
				.update();
		if (updated != 1) {
			throw new IllegalStateException(
					"Cannot mark operation " + operationId + " as FAILED: expected 1 PROCESSING row, updated " + updated);
		}
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void markFailedWithResult(UUID tenantId, UUID operationId, String resultJson, String errorMessage) {
		requireActiveTransaction("OperationRequestSupport.markFailedWithResult");
		int updated = jdbc.sql("""
				UPDATE operation_requests
				SET status = 'FAILED',
				    result_data = CAST(:resultJson AS JSONB),
				    error_message = :errorMessage,
				    updated_at = now()
				WHERE tenant_id = :tenantId
				  AND operation_id = :operationId
				  AND status = 'PROCESSING'
				""")
				.param("tenantId", tenantId)
				.param("operationId", operationId)
				.param("resultJson", resultJson)
				.param("errorMessage", errorMessage)
				.update();
		if (updated != 1) {
			throw new IllegalStateException(
					"Cannot mark operation " + operationId + " as FAILED: expected 1 PROCESSING row, updated " + updated);
		}
	}

	private static void requireActiveTransaction(String methodName) {
		if (!TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException(methodName + " requires an active database transaction.");
		}
	}

	private Optional<UUID> tryInsertProcessing(
			UUID tenantId,
			String operationType,
			String requestKey,
			String requestHash,
			UUID actorUserId,
			String sourceService,
			String initialResultJson) {
		return jdbc.sql("""
				INSERT INTO operation_requests (
				    tenant_id, operation_type, request_key, request_hash,
				    actor_user_id, source_service, status, result_data
				)
				VALUES (
				    :tenantId, :operationType, :requestKey, :requestHash,
				    :actorUserId, :sourceService, 'PROCESSING', CAST(:initialResultJson AS JSONB)
				)
				ON CONFLICT (tenant_id, operation_type, request_key) DO NOTHING
				RETURNING operation_id
				""")
				.param("tenantId", tenantId)
				.param("operationType", operationType)
				.param("requestKey", requestKey)
				.param("requestHash", requestHash)
				.param("actorUserId", actorUserId)
				.param("sourceService", sourceService)
				.param("initialResultJson", initialResultJson)
				.query(UUID.class)
				.optional();
	}

	private Optional<ExistingOperation> findExisting(UUID tenantId, String operationType, String requestKey) {
		return jdbc.sql("""
				SELECT operation_id, request_hash, actor_user_id, source_service, status, result_data::text AS result_json
				FROM operation_requests
				WHERE tenant_id = :tenantId
				  AND operation_type = :operationType
				  AND request_key = :requestKey
				""")
				.param("tenantId", tenantId)
				.param("operationType", operationType)
				.param("requestKey", requestKey)
				.query((rs, rowNum) -> new ExistingOperation(
						rs.getObject("operation_id", UUID.class),
						rs.getString("request_hash"),
						rs.getObject("actor_user_id", UUID.class),
						rs.getString("source_service"),
						rs.getString("status"),
						rs.getString("result_json")))
				.optional();
	}

	public record ClaimResult(boolean claimed, UUID operationId, String status, String existingResultJson) {
	}

	private record ExistingOperation(
			UUID operationId,
			String requestHash,
			UUID actorUserId,
			String sourceService,
			String status,
			String resultJson) {
	}
}
