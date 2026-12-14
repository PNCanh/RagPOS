package com.ragpos.product_service.adapter.out.persistence;

import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * PostgreSQL-backed idempotency claim/replay support using operation_requests (G3, G4).
 * Must be invoked inside the same local @Transactional boundary as the business write
 * so failed business writes roll back the claimed operation cleanly.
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
			throw ProductException.badRequest(
					"MISSING_IDEMPOTENCY_KEY",
					"Thiếu khóa chống lặp Idempotency-Key.",
					Map.of("Idempotency-Key", "Header Idempotency-Key là bắt buộc."));
		}
		String trimmed = rawKey.trim();
		if (trimmed.length() > MAX_REQUEST_KEY_LENGTH) {
			throw ProductException.badRequest(
					"INVALID_IDEMPOTENCY_KEY",
					"Khóa chống lặp vượt quá 128 ký tự.",
					Map.of("Idempotency-Key", "Idempotency-Key tối đa 128 ký tự."));
		}
		return trimmed;
	}

	public ClaimResult claimOrReplay(
			UUID tenantId,
			ProductOperationType operationType,
			String rawRequestKey,
			String requestHash,
			UUID actorUserId,
			String sourceService) {
		String requestKey = normalizeRequestKey(rawRequestKey);

		for (int attempt = 0; attempt < 2; attempt++) {
			Optional<UUID> inserted = tryInsertProcessing(
					tenantId, operationType.name(), requestKey, requestHash, actorUserId, sourceService);
			if (inserted.isPresent()) {
				return new ClaimResult(true, inserted.get(), "PROCESSING", null);
			}

			Optional<ExistingOperation> existingOpt = findExisting(tenantId, operationType.name(), requestKey);
			if (existingOpt.isEmpty()) {
				// Concurrent transaction rolled back between conflict and read; retry insert once.
				continue;
			}

			ExistingOperation existing = existingOpt.get();
			if (existing.actorUserId() != null && !existing.actorUserId().equals(actorUserId)) {
				throw ProductException.forbidden(
						"IDEMPOTENCY_ACTOR_MISMATCH",
						"Khóa chống lặp không thuộc quyền truy cập của người dùng hiện tại.");
			}
			if (!existing.requestHash().equals(requestHash)) {
				throw ProductException.idempotencyConflict(
						"Nội dung yêu cầu không khớp với thao tác gốc của khóa chống lặp này.");
			}

			return switch (existing.status()) {
				case "SUCCEEDED" -> new ClaimResult(false, existing.operationId(), existing.status(), existing.resultJson());
				case "PROCESSING", "NEEDS_RECONCILIATION" -> throw ProductException.inProgress(
						"Thao tác với khóa chống lặp này đang được xử lý.");
				case "FAILED" -> throw ProductException.conflict(
						"OPERATION_ALREADY_FAILED",
						"Thao tác trước đó với khóa này đã thất bại; hãy dùng khóa mới để thử lại.");
				default -> throw ProductException.serviceUnavailable(
						"OPERATION_STATE_UNKNOWN", "Trạng thái thao tác không xác định.");
			};
		}

		throw ProductException.inProgress("Không thể nhận khóa thao tác đồng thời, vui lòng thử lại.");
	}

	public void markSucceeded(UUID tenantId, UUID operationId, String resultJson) {
		jdbc.sql("""
				UPDATE operation_requests
				SET status = 'SUCCEEDED',
				    result_data = CAST(:resultJson AS JSONB),
				    updated_at = now()
				WHERE tenant_id = :tenantId AND operation_id = :operationId
				""")
				.param("tenantId", tenantId)
				.param("operationId", operationId)
				.param("resultJson", resultJson)
				.update();
	}

	public void markFailed(UUID tenantId, UUID operationId, String errorMessage) {
		jdbc.sql("""
				UPDATE operation_requests
				SET status = 'FAILED',
				    error_message = :errorMessage,
				    updated_at = now()
				WHERE tenant_id = :tenantId AND operation_id = :operationId
				""")
				.param("tenantId", tenantId)
				.param("operationId", operationId)
				.param("errorMessage", errorMessage)
				.update();
	}

	private Optional<UUID> tryInsertProcessing(
			UUID tenantId,
			String operationType,
			String requestKey,
			String requestHash,
			UUID actorUserId,
			String sourceService) {
		return jdbc.sql("""
				INSERT INTO operation_requests (
				    tenant_id, operation_type, request_key, request_hash,
				    actor_user_id, source_service, status
				)
				VALUES (
				    :tenantId, :operationType, :requestKey, :requestHash,
				    :actorUserId, :sourceService, 'PROCESSING'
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
				.query(UUID.class)
				.optional();
	}

	private Optional<ExistingOperation> findExisting(UUID tenantId, String operationType, String requestKey) {
		return jdbc.sql("""
				SELECT operation_id, request_hash, actor_user_id, status, result_data::text AS result_json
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
			String status,
			String resultJson) {
	}
}
