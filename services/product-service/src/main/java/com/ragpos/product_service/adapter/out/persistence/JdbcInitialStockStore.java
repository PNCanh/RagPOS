package com.ragpos.product_service.adapter.out.persistence;

import com.ragpos.product_service.application.port.out.InitialStockStore;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcInitialStockStore implements InitialStockStore {

	private final JdbcClient jdbc;

	public JdbcInitialStockStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public Optional<InitialStockIntentRecord> findByProductId(UUID tenantId, UUID productId) {
		return jdbc.sql("""
				SELECT product_id, tenant_id, intent_type, create_request_key, stock_in_request_key,
				       attempt_version, initial_quantity, status, inventory_voucher_id, attempt_count,
				       lease_token, locked_until, next_retry_at, last_error_code, last_error,
				       attempt_actor_id, created_by, created_at, updated_at
				FROM product_initial_stock_intents
				WHERE tenant_id = :tenantId AND product_id = :productId
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query(JdbcInitialStockStore::mapRow)
				.optional();
	}

	@Override
	@Transactional
	public ClaimLeaseResult claimForAttempt(
			UUID tenantId,
			UUID productId,
			boolean manualRetry,
			UUID retryActorId,
			Instant now,
			Duration leaseDuration,
			UUID retryOperationId,
			Long boundAttemptVersion) {
		InitialStockIntentRecord current = jdbc.sql("""
				SELECT product_id, tenant_id, intent_type, create_request_key, stock_in_request_key,
				       attempt_version, initial_quantity, status, inventory_voucher_id, attempt_count,
				       lease_token, locked_until, next_retry_at, last_error_code, last_error,
				       attempt_actor_id, created_by, created_at, updated_at
				FROM product_initial_stock_intents
				WHERE tenant_id = :tenantId AND product_id = :productId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query(JdbcInitialStockStore::mapRow)
				.optional()
				.orElseThrow(() -> ProductException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy yêu cầu khởi tạo tồn ban đầu."));

		if (current.status() == InitialStockStatus.SUCCEEDED) {
			if (retryOperationId != null) {
				markSpecificRetryOperationSucceeded(tenantId, retryOperationId, productId);
			}
			return new ClaimLeaseResult(ClaimStatus.ALREADY_SUCCEEDED, current);
		}
		if (boundAttemptVersion != null) {
			if (current.attemptVersion() > boundAttemptVersion) {
				if (retryOperationId != null) {
					markSpecificRetryOperationFailed(
							tenantId, retryOperationId, productId, boundAttemptVersion,
							"PRIOR_RETRY_ATTEMPT_SUPERSEDED",
							"Lần thử lại trước đã thất bại; hãy dùng khóa chống lặp mới để thử lại.");
				}
				return new ClaimLeaseResult(ClaimStatus.BOUND_ATTEMPT_ALREADY_FAILED, current);
			}
			if (current.attemptVersion() == boundAttemptVersion && current.status() == InitialStockStatus.FAILED) {
				if (retryOperationId != null) {
					markSpecificRetryOperationFailed(
							tenantId, retryOperationId, productId, boundAttemptVersion,
							current.lastErrorCode(), current.lastError());
				}
				return new ClaimLeaseResult(ClaimStatus.BOUND_ATTEMPT_ALREADY_FAILED, current);
			}
		}
		if (current.status() == InitialStockStatus.FAILED && !manualRetry) {
			return new ClaimLeaseResult(ClaimStatus.SKIPPED_FAILED_FOR_SWEEPER, current);
		}
		if (current.lockedUntil() != null && current.lockedUntil().isAfter(now)) {
			if (retryOperationId != null && boundAttemptVersion == null) {
				bindRetryOperationAttemptVersion(tenantId, retryOperationId, productId, current.attemptVersion());
			}
			return new ClaimLeaseResult(ClaimStatus.IN_PROGRESS, current);
		}

		long nextAttemptVersion = current.attemptVersion();
		String nextRequestKey = current.stockInRequestKey();
		InitialStockStatus nextStatus = current.status();
		UUID nextAttemptActorId = current.attemptActorId() != null ? current.attemptActorId() : current.createdBy();

		if (current.status() == InitialStockStatus.FAILED && manualRetry) {
			nextAttemptVersion = current.attemptVersion() + 1;
			String prefix = current.intentType() == InitialStockIntentType.ZERO_BALANCE_INIT ? "init0:" : "init-pos:";
			nextRequestKey = prefix + productId + ":v" + nextAttemptVersion;
			nextStatus = InitialStockStatus.PENDING;
			if (retryActorId != null) {
				nextAttemptActorId = retryActorId;
			}
		}

		if (retryOperationId != null) {
			bindRetryOperationAttemptVersion(tenantId, retryOperationId, productId, nextAttemptVersion);
		}

		UUID newLeaseToken = UUID.randomUUID();
		Instant newLockedUntil = now.plus(leaseDuration);

		InitialStockIntentRecord claimed = jdbc.sql("""
				UPDATE product_initial_stock_intents
				SET stock_in_request_key = :requestKey,
				    attempt_version = :attemptVersion,
				    attempt_actor_id = :attemptActorId,
				    status = :status,
				    attempt_count = attempt_count + 1,
				    lease_token = :leaseToken,
				    locked_until = :lockedUntil,
				    updated_at = now()
				WHERE tenant_id = :tenantId AND product_id = :productId
				RETURNING product_id, tenant_id, intent_type, create_request_key, stock_in_request_key,
				          attempt_version, initial_quantity, status, inventory_voucher_id, attempt_count,
				          lease_token, locked_until, next_retry_at, last_error_code, last_error,
				          attempt_actor_id, created_by, created_at, updated_at
				""")
				.param("requestKey", nextRequestKey)
				.param("attemptVersion", nextAttemptVersion)
				.param("attemptActorId", nextAttemptActorId)
				.param("status", nextStatus.name())
				.param("leaseToken", newLeaseToken)
				.param("lockedUntil", Timestamp.from(newLockedUntil))
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query(JdbcInitialStockStore::mapRow)
				.single();

		return new ClaimLeaseResult(ClaimStatus.CLAIMED, claimed);
	}

	@Override
	@Transactional
	public boolean recordFencedFailure(
			UUID tenantId,
			UUID productId,
			String stockInRequestKey,
			long attemptVersion,
			UUID leaseToken,
			InitialStockStatus nextStatus,
			Instant nextRetryAt,
			String errorCode,
			String errorMessage) {
		int updated = jdbc.sql("""
				UPDATE product_initial_stock_intents
				SET status = :nextStatus,
				    lease_token = NULL,
				    locked_until = NULL,
				    next_retry_at = :nextRetryAt,
				    last_error_code = :errorCode,
				    last_error = :errorMessage,
				    updated_at = now()
				WHERE tenant_id = :tenantId
				  AND product_id = :productId
				  AND stock_in_request_key = :requestKey
				  AND attempt_version = :attemptVersion
				  AND lease_token = :leaseToken
				  AND status <> 'SUCCEEDED'
				""")
				.param("nextStatus", nextStatus.name())
				.param("nextRetryAt", nextRetryAt == null ? null : Timestamp.from(nextRetryAt))
				.param("errorCode", errorCode)
				.param("errorMessage", errorMessage)
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("requestKey", stockInRequestKey)
				.param("attemptVersion", attemptVersion)
				.param("leaseToken", leaseToken)
				.update();
		if (updated == 1 && nextStatus == InitialStockStatus.FAILED) {
			reconcileProcessingRetryOperationsFailed(tenantId, productId, attemptVersion, errorCode, errorMessage);
		}
		return updated == 1;
	}

	@Override
	@Transactional
	public boolean recordFencedSuccess(
			UUID tenantId,
			UUID productId,
			String stockInRequestKey,
			long attemptVersion,
			UUID leaseToken,
			UUID inventoryVoucherId) {
		int updated = jdbc.sql("""
				UPDATE product_initial_stock_intents
				SET status = 'SUCCEEDED',
				    inventory_voucher_id = COALESCE(inventory_voucher_id, :voucherId),
				    lease_token = NULL,
				    locked_until = NULL,
				    next_retry_at = NULL,
				    last_error_code = NULL,
				    last_error = NULL,
				    updated_at = now()
				WHERE tenant_id = :tenantId
				  AND product_id = :productId
				  AND stock_in_request_key = :requestKey
				  AND attempt_version = :attemptVersion
				  AND lease_token = :leaseToken
				  AND status <> 'SUCCEEDED'
				""")
				.param("voucherId", inventoryVoucherId)
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("requestKey", stockInRequestKey)
				.param("attemptVersion", attemptVersion)
				.param("leaseToken", leaseToken)
				.update();
		if (updated == 1) {
			reconcileProcessingRetryOperationsSucceeded(tenantId, productId);
			return true;
		}
		return false;
	}

	@Override
	@Transactional
	public InitialStockIntentRecord forceReconciledSuccess(
			UUID tenantId,
			UUID productId,
			UUID verifiedVoucherId) {
		InitialStockIntentRecord current = jdbc.sql("""
				SELECT product_id, tenant_id, intent_type, create_request_key, stock_in_request_key,
				       attempt_version, initial_quantity, status, inventory_voucher_id, attempt_count,
				       lease_token, locked_until, next_retry_at, last_error_code, last_error,
				       attempt_actor_id, created_by, created_at, updated_at
				FROM product_initial_stock_intents
				WHERE tenant_id = :tenantId AND product_id = :productId
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query(JdbcInitialStockStore::mapRow)
				.single();

		if (current.status() == InitialStockStatus.SUCCEEDED) {
			reconcileProcessingRetryOperationsSucceeded(tenantId, productId);
			return current;
		}

		InitialStockIntentRecord reconciled = jdbc.sql("""
				UPDATE product_initial_stock_intents
				SET status = 'SUCCEEDED',
				    inventory_voucher_id = COALESCE(inventory_voucher_id, :voucherId),
				    lease_token = NULL,
				    locked_until = NULL,
				    next_retry_at = NULL,
				    last_error_code = NULL,
				    last_error = NULL,
				    updated_at = now()
				WHERE tenant_id = :tenantId AND product_id = :productId AND status <> 'SUCCEEDED'
				RETURNING product_id, tenant_id, intent_type, create_request_key, stock_in_request_key,
				          attempt_version, initial_quantity, status, inventory_voucher_id, attempt_count,
				          lease_token, locked_until, next_retry_at, last_error_code, last_error,
				          attempt_actor_id, created_by, created_at, updated_at
				""")
				.param("voucherId", verifiedVoucherId)
				.param("tenantId", tenantId)
				.param("productId", productId)
				.query(JdbcInitialStockStore::mapRow)
				.single();
		reconcileProcessingRetryOperationsSucceeded(tenantId, productId);
		return reconciled;
	}

	@Override
	@Transactional
	public void recordRetryAudit(
			UUID tenantId,
			UUID productId,
			UUID actorUserId,
			String beforeStatus,
			long beforeAttemptVersion,
			InitialStockIntentRecord afterIntent) {
		if (actorUserId == null || afterIntent == null) {
			return;
		}
		String beforeJson = "{\"initialStockStatus\":\"" + beforeStatus
				+ "\",\"attemptVersion\":" + beforeAttemptVersion + "}";
		StringBuilder after = new StringBuilder();
		after.append("{\"initialStockStatus\":\"").append(afterIntent.status().name()).append("\"")
				.append(",\"attemptVersion\":").append(afterIntent.attemptVersion());
		if (afterIntent.inventoryVoucherId() != null) {
			after.append(",\"inventoryVoucherId\":\"").append(afterIntent.inventoryVoucherId()).append("\"");
		}
		if (afterIntent.lastErrorCode() != null && !afterIntent.lastErrorCode().isBlank()) {
			after.append(",\"lastErrorCode\":\"").append(afterIntent.lastErrorCode().replace("\"", "")).append("\"");
		}
		after.append("}");

		jdbc.sql("""
				INSERT INTO product_change_logs (tenant_id, product_id, action, before_data, after_data, actor_user_id)
				VALUES (:tenantId, :productId, 'RETRY_INITIAL_STOCK', CAST(:beforeJson AS JSONB), CAST(:afterJson AS JSONB), :actorUserId)
				""")
				.param("tenantId", tenantId)
				.param("productId", productId)
				.param("beforeJson", beforeJson)
				.param("afterJson", after.toString())
				.param("actorUserId", actorUserId)
				.update();
	}

	private void bindRetryOperationAttemptVersion(UUID tenantId, UUID operationId, UUID productId, long attemptVersion) {
		String boundJson = "{\"resourceId\":\"" + productId + "\",\"productId\":\"" + productId
				+ "\",\"attemptVersion\":" + attemptVersion + "}";
		jdbc.sql("""
				UPDATE operation_requests
				SET result_data = CAST(:resultJson AS JSONB),
				    updated_at = now()
				WHERE tenant_id = :tenantId
				  AND operation_id = :operationId
				  AND status IN ('PROCESSING', 'NEEDS_RECONCILIATION')
				""")
				.param("resultJson", boundJson)
				.param("tenantId", tenantId)
				.param("operationId", operationId)
				.update();
	}

	private void markSpecificRetryOperationSucceeded(UUID tenantId, UUID operationId, UUID productId) {
		String opJson = "{\"resourceId\":\"" + productId + "\",\"productId\":\"" + productId
				+ "\",\"initialStockStatus\":\"SUCCEEDED\"}";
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
				.param("resultJson", opJson)
				.param("tenantId", tenantId)
				.param("operationId", operationId)
				.update();
	}

	private void markSpecificRetryOperationFailed(
			UUID tenantId,
			UUID operationId,
			UUID productId,
			long attemptVersion,
			String errorCode,
			String errorMessage) {
		String safeCode = sanitizeJsonCode(errorCode);
		String safeMsg = sanitizeJsonMessage(errorMessage);
		String opJson = "{\"resourceId\":\"" + productId + "\",\"productId\":\"" + productId
				+ "\",\"attemptVersion\":" + attemptVersion
				+ ",\"errorCode\":\"" + safeCode
				+ "\",\"rejectionClass\":\"DEFINITIVE_BUSINESS_REJECTION\",\"initialStockStatus\":\"FAILED\"}";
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
				.param("resultJson", opJson)
				.param("errorMessage", safeMsg)
				.param("tenantId", tenantId)
				.param("operationId", operationId)
				.update();
	}

	private void reconcileProcessingRetryOperationsSucceeded(UUID tenantId, UUID productId) {
		String opJson = "{\"resourceId\":\"" + productId + "\",\"productId\":\"" + productId
				+ "\",\"initialStockStatus\":\"SUCCEEDED\"}";
		jdbc.sql("""
				UPDATE operation_requests
				SET status = 'SUCCEEDED',
				    result_data = CAST(:resultJson AS JSONB),
				    error_message = NULL,
				    updated_at = now()
				WHERE tenant_id = :tenantId
				  AND operation_type = 'RETRY_INITIAL_STOCK'
				  AND status IN ('PROCESSING', 'NEEDS_RECONCILIATION')
				  AND COALESCE(result_data ->> 'resourceId', result_data ->> 'productId') = :productIdText
				""")
				.param("resultJson", opJson)
				.param("tenantId", tenantId)
				.param("productIdText", productId.toString())
				.update();
	}

	private void reconcileProcessingRetryOperationsFailed(
			UUID tenantId,
			UUID productId,
			long attemptVersion,
			String errorCode,
			String errorMessage) {
		String safeCode = sanitizeJsonCode(errorCode);
		String safeMsg = sanitizeJsonMessage(errorMessage);
		String opJson = "{\"resourceId\":\"" + productId + "\",\"productId\":\"" + productId
				+ "\",\"attemptVersion\":" + attemptVersion
				+ ",\"errorCode\":\"" + safeCode
				+ "\",\"rejectionClass\":\"DEFINITIVE_BUSINESS_REJECTION\",\"initialStockStatus\":\"FAILED\"}";
		jdbc.sql("""
				UPDATE operation_requests
				SET status = 'FAILED',
				    result_data = CAST(:resultJson AS JSONB),
				    error_message = :errorMessage,
				    updated_at = now()
				WHERE tenant_id = :tenantId
				  AND operation_type = 'RETRY_INITIAL_STOCK'
				  AND status IN ('PROCESSING', 'NEEDS_RECONCILIATION')
				  AND COALESCE(result_data ->> 'resourceId', result_data ->> 'productId') = :productIdText
				  AND result_data ->> 'attemptVersion' IS NOT NULL
				  AND (result_data ->> 'attemptVersion')::bigint <= :attemptVersion
				""")
				.param("resultJson", opJson)
				.param("errorMessage", safeMsg)
				.param("tenantId", tenantId)
				.param("productIdText", productId.toString())
				.param("attemptVersion", attemptVersion)
				.update();
	}

	private static String sanitizeJsonCode(String rawCode) {
		if (rawCode == null || rawCode.isBlank()) {
			return "INVENTORY_ERROR";
		}
		String cleaned = rawCode.replaceAll("[^A-Za-z0-9_.-]", "");
		return cleaned.isEmpty() ? "INVENTORY_ERROR" : cleaned.substring(0, Math.min(60, cleaned.length()));
	}

	private static String sanitizeJsonMessage(String rawMessage) {
		if (rawMessage == null || rawMessage.isBlank()) {
			return "Thao tác khởi tạo tồn ban đầu đã thất bại.";
		}
		String cleaned = rawMessage.replaceAll("[\\r\\n\"]+", " ").trim();
		return cleaned.length() <= 240 ? cleaned : cleaned.substring(0, 240);
	}

	@Override
	public List<PendingIntentKey> findRecoverableIntents(Instant now, Instant pendingCutoff, int limit) {
		return jdbc.sql("""
				SELECT tenant_id, product_id
				FROM product_initial_stock_intents
				WHERE (
				        (status = 'PENDING' AND updated_at <= :pendingCutoff)
				        OR (status = 'RETRY_REQUIRED' AND (next_retry_at IS NULL OR next_retry_at <= :now))
				      )
				  AND (locked_until IS NULL OR locked_until <= :now)
				ORDER BY updated_at ASC
				LIMIT :limit
				""")
				.param("pendingCutoff", Timestamp.from(pendingCutoff))
				.param("now", Timestamp.from(now))
				.param("limit", limit)
				.query((rs, rowNum) -> new PendingIntentKey(
						rs.getObject("tenant_id", UUID.class),
						rs.getObject("product_id", UUID.class)))
				.list();
	}

	private static InitialStockIntentRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
		return new InitialStockIntentRecord(
				rs.getObject("product_id", UUID.class),
				rs.getObject("tenant_id", UUID.class),
				InitialStockIntentType.valueOf(rs.getString("intent_type")),
				rs.getString("create_request_key"),
				rs.getString("stock_in_request_key"),
				rs.getLong("attempt_version"),
				rs.getBigDecimal("initial_quantity"),
				InitialStockStatus.valueOf(rs.getString("status")),
				rs.getObject("inventory_voucher_id", UUID.class),
				rs.getInt("attempt_count"),
				rs.getObject("lease_token", UUID.class),
				toInstant(rs.getTimestamp("locked_until")),
				toInstant(rs.getTimestamp("next_retry_at")),
				rs.getString("last_error_code"),
				rs.getString("last_error"),
				rs.getObject("attempt_actor_id", UUID.class),
				rs.getObject("created_by", UUID.class),
				toInstant(rs.getTimestamp("created_at")),
				toInstant(rs.getTimestamp("updated_at")));
	}

	private static Instant toInstant(Timestamp ts) {
		return ts == null ? null : ts.toInstant();
	}
}
