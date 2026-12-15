package com.ragpos.product_service.adapter.out.persistence;

import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * PostgreSQL-backed idempotency claim/replay support using operation_requests (G3, G4, D2-02, D2-03, D2-08A/B).
 * Enforces active transaction, non-null user actor identity, and terminal state guards.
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

	@Transactional(propagation = Propagation.MANDATORY)
	public ClaimResult claimOrReplay(
			UUID tenantId,
			ProductOperationType operationType,
			String rawRequestKey,
			String requestHash,
			UUID actorUserId,
			String sourceService) {
		return claimOrReplay(tenantId, operationType, rawRequestKey, requestHash, actorUserId, sourceService, null);
	}

	/**
	 * Claims an operation or replays an existing one. Optionally records initialResourceId at claim time
	 * in result_data so lookup authorization (D2-02) never depends solely on post-SUCCEEDED result_data.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public ClaimResult claimOrReplay(
			UUID tenantId,
			ProductOperationType operationType,
			String rawRequestKey,
			String requestHash,
			UUID actorUserId,
			String sourceService,
			UUID initialResourceId) {
		requireActiveTransaction("OperationRequestSupport.claimOrReplay");
		if (tenantId == null) {
			throw ProductException.unauthorized("UNAUTHORIZED", "Thiếu thông tin hộ kinh doanh.");
		}
		if (actorUserId == null) {
			throw ProductException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người thực hiện thao tác.");
		}
		String requestKey = normalizeRequestKey(rawRequestKey);
		String initialResultJson = initialResourceId == null
				? null
				: "{\"resourceId\":\"" + initialResourceId + "\"}";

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
			// D2-03: Fail-closed when existing operation has null actor or belongs to another actor.
			if (existing.actorUserId() == null || !existing.actorUserId().equals(actorUserId)) {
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

	/**
	 * Claims or resumes a RETRY_INITIAL_STOCK operation (D3-01).
	 * Unlike single-TX mutations, a crash mid-retry may leave RETRY_INITIAL_STOCK in PROCESSING
	 * after its lease expired or after initial stock succeeded; caller inspects EXISTING_PROCESSING
	 * against live product_initial_stock_intents before returning IN_PROGRESS or taking over cleanly.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public RetryClaimResult claimOrResumeRetryOperation(
			UUID tenantId,
			String rawRequestKey,
			String requestHash,
			UUID actorUserId,
			String sourceService,
			UUID productId) {
		requireActiveTransaction("OperationRequestSupport.claimOrResumeRetryOperation");
		if (tenantId == null) {
			throw ProductException.unauthorized("UNAUTHORIZED", "Thiếu thông tin hộ kinh doanh.");
		}
		if (actorUserId == null) {
			throw ProductException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người thực hiện thao tác.");
		}
		if (productId == null) {
			throw ProductException.badRequest("PRODUCT_REQUIRED", "Thiếu mã sản phẩm.");
		}
		String requestKey = normalizeRequestKey(rawRequestKey);
		String initialResultJson = "{\"resourceId\":\"" + productId + "\",\"productId\":\"" + productId + "\"}";

		for (int attempt = 0; attempt < 2; attempt++) {
			Optional<UUID> inserted = tryInsertProcessing(
					tenantId, ProductOperationType.RETRY_INITIAL_STOCK.name(),
					requestKey, requestHash, actorUserId, sourceService, initialResultJson);
			if (inserted.isPresent()) {
				return new RetryClaimResult(RetryClaimStatus.CLAIMED, inserted.get(), null, null);
			}

			Optional<ExistingOperation> existingOpt = findExistingForUpdate(
					tenantId, ProductOperationType.RETRY_INITIAL_STOCK.name(), requestKey);
			if (existingOpt.isEmpty()) {
				continue;
			}
			ExistingOperation existing = existingOpt.get();
			if (existing.actorUserId() == null || !existing.actorUserId().equals(actorUserId)) {
				throw ProductException.forbidden(
						"IDEMPOTENCY_ACTOR_MISMATCH",
						"Khóa chống lặp không thuộc quyền truy cập của người dùng hiện tại.");
			}
			if (!existing.requestHash().equals(requestHash)) {
				throw ProductException.idempotencyConflict(
						"Nội dung yêu cầu không khớp với thao tác gốc của khóa chống lặp này.");
			}
			Long boundAttemptVersion = extractAttemptVersion(existing.resultJson());
			return switch (existing.status()) {
				case "SUCCEEDED" -> new RetryClaimResult(
						RetryClaimStatus.REPLAY_SUCCEEDED, existing.operationId(), existing.resultJson(), boundAttemptVersion);
				case "PROCESSING", "NEEDS_RECONCILIATION" -> new RetryClaimResult(
						RetryClaimStatus.EXISTING_PROCESSING, existing.operationId(), existing.resultJson(), boundAttemptVersion);
				case "FAILED" -> throw ProductException.conflict(
						"OPERATION_ALREADY_FAILED",
						"Thao tác trước đó với khóa này đã thất bại; hãy dùng khóa mới để thử lại.");
				default -> throw ProductException.serviceUnavailable(
						"OPERATION_STATE_UNKNOWN", "Trạng thái thao tác không xác định.");
			};
		}
		throw ProductException.inProgress("Không thể nhận khóa thao tác đồng thời, vui lòng thử lại.");
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void markSucceededIfProcessing(UUID tenantId, UUID operationId, String resultJson) {
		requireActiveTransaction("OperationRequestSupport.markSucceededIfProcessing");
		jdbc.sql("""
				UPDATE operation_requests
				SET status = 'SUCCEEDED',
				    result_data = CAST(:resultJson AS JSONB),
				    error_message = NULL,
				    updated_at = now()
				WHERE tenant_id = :tenantId
				  AND operation_id = :operationId
				  AND status IN ('PROCESSING', 'NEEDS_RECONCILIATION')
				""")
				.param("tenantId", tenantId)
				.param("operationId", operationId)
				.param("resultJson", resultJson)
				.update();
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public void markFailedWithSafeResultIfProcessing(
			UUID tenantId,
			UUID operationId,
			String resultJson,
			String sanitizedErrorMessage) {
		requireActiveTransaction("OperationRequestSupport.markFailedWithSafeResultIfProcessing");
		jdbc.sql("""
				UPDATE operation_requests
				SET status = 'FAILED',
				    result_data = CAST(:resultJson AS JSONB),
				    error_message = :errorMessage,
				    updated_at = now()
				WHERE tenant_id = :tenantId
				  AND operation_id = :operationId
				  AND status IN ('PROCESSING', 'NEEDS_RECONCILIATION')
				""")
				.param("tenantId", tenantId)
				.param("operationId", operationId)
				.param("resultJson", resultJson)
				.param("errorMessage", sanitizedErrorMessage)
				.update();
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

	private Optional<ExistingOperation> findExistingForUpdate(UUID tenantId, String operationType, String requestKey) {
		return jdbc.sql("""
				SELECT operation_id, request_hash, actor_user_id, status, result_data::text AS result_json
				FROM operation_requests
				WHERE tenant_id = :tenantId
				  AND operation_type = :operationType
				  AND request_key = :requestKey
				FOR UPDATE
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

	public enum RetryClaimStatus {
		CLAIMED,
		REPLAY_SUCCEEDED,
		EXISTING_PROCESSING
	}

	public record RetryClaimResult(
			RetryClaimStatus status,
			UUID operationId,
			String existingResultJson,
			Long boundAttemptVersion) {
		public RetryClaimResult(RetryClaimStatus status, UUID operationId, String existingResultJson) {
			this(status, operationId, existingResultJson, null);
		}
	}

	private static Long extractAttemptVersion(String json) {
		if (json == null || json.isBlank()) {
			return null;
		}
		java.util.regex.Matcher m = java.util.regex.Pattern
				.compile("\"attemptVersion\"\\s*:\\s*(\\d+)")
				.matcher(json);
		if (m.find()) {
			try {
				return Long.parseLong(m.group(1));
			} catch (NumberFormatException ignored) {
				return null;
			}
		}
		return null;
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
