package com.ragpos.product_service.application.command;

import com.ragpos.product_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.product_service.adapter.out.persistence.JdbcProductStore;
import com.ragpos.product_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.product_service.adapter.out.persistence.OperationRequestSupport.RetryClaimResult;
import com.ragpos.product_service.adapter.out.persistence.OperationRequestSupport.RetryClaimStatus;
import com.ragpos.product_service.application.policy.RetryInitialStockPermissionPolicy;
import com.ragpos.product_service.application.port.out.InitialStockStore;
import com.ragpos.product_service.application.port.out.InitialStockStore.ClaimLeaseResult;
import com.ragpos.product_service.application.port.out.InitialStockStore.ClaimStatus;
import com.ragpos.product_service.application.port.out.InitialStockStore.InitialStockIntentRecord;
import com.ragpos.product_service.application.port.out.InitialStockStore.PendingIntentKey;
import com.ragpos.product_service.application.port.out.InventoryProvisionClient;
import com.ragpos.product_service.application.port.out.InventoryProvisionClient.OperationReconcileOutcome;
import com.ragpos.product_service.application.port.out.InventoryProvisionClient.ProvisionOutcome;
import com.ragpos.product_service.application.port.out.ProductStore.ProductView;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Recoverable initial stock orchestration for both ZERO_BALANCE_INIT and POSITIVE_INITIAL_STOCK
 * (FR-PROD06, P13-P14, V2-02, V2-06, V3-05, V4-02, D3-01..D3-05, D3-09).
 *
 * Strictly separates TX1 (claim lease) -> HTTP (outside DB TX) -> TX2 (fenced outcome) -> TX3 (V4-02 reconcile).
 */
@Service
public class RetryInitialStock implements InitialStockDispatcher {

	private static final Logger log = LoggerFactory.getLogger(RetryInitialStock.class);

	public static final Duration LEASE_DURATION = Duration.ofSeconds(30);
	public static final Duration PENDING_SWEEP_THRESHOLD = Duration.ofSeconds(15);
	public static final Duration RETRY_BACKOFF = Duration.ofSeconds(30);
	private static final int SWEEP_BATCH_SIZE = 50;

	private final InitialStockStore initialStockStore;
	private final InventoryProvisionClient inventoryClient;
	private final RetryInitialStockPermissionPolicy permissionPolicy;
	private final JdbcProductStore productStore;
	private final OperationRequestSupport operations;
	private final TransactionTemplate txTemplate;
	private final Clock clock;

	@Autowired
	public RetryInitialStock(
			InitialStockStore initialStockStore,
			InventoryProvisionClient inventoryClient,
			RetryInitialStockPermissionPolicy permissionPolicy,
			JdbcProductStore productStore,
			OperationRequestSupport operations,
			PlatformTransactionManager transactionManager) {
		this(initialStockStore, inventoryClient, permissionPolicy, productStore, operations,
				new TransactionTemplate(Objects.requireNonNull(transactionManager, "PlatformTransactionManager is required.")),
				Clock.systemUTC());
	}

	public RetryInitialStock(
			InitialStockStore initialStockStore,
			InventoryProvisionClient inventoryClient,
			RetryInitialStockPermissionPolicy permissionPolicy,
			JdbcProductStore productStore,
			OperationRequestSupport operations,
			TransactionTemplate txTemplate,
			Clock clock) {
		this.initialStockStore = Objects.requireNonNull(initialStockStore, "InitialStockStore is required.");
		this.inventoryClient = Objects.requireNonNull(inventoryClient, "InventoryProvisionClient is required.");
		this.permissionPolicy = Objects.requireNonNull(permissionPolicy, "RetryInitialStockPermissionPolicy is required.");
		this.productStore = productStore;
		this.operations = Objects.requireNonNull(operations, "OperationRequestSupport is required.");
		this.txTemplate = Objects.requireNonNull(txTemplate, "TransactionTemplate is required.");
		this.clock = Objects.requireNonNull(clock, "Clock is required.");
	}

	/**
	 * Public manual retry path (D3-01, D3-02, D3-03).
	 * Idempotency-Key is ALWAYS mandatory and enforced via OperationRequestSupport without any null-dependency bypass.
	 */
	public InitialStockStatusView retryForProduct(
			UUID tenantId,
			UUID actorUserId,
			Set<String> permissions,
			UUID productId,
			String rawRequestKey) {
		if (actorUserId == null) {
			throw ProductException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người thực hiện thao tác.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);

		InitialStockIntentRecord current = initialStockStore.findByProductId(tenantId, productId)
				.orElseThrow(() -> ProductException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm."));

		String requiredPermission = permissionPolicy.requiredPermission(current.intentType());
		if (permissions == null || !permissions.contains(requiredPermission)) {
			throw ProductException.forbidden(
					"FORBIDDEN", "Không có quyền thử lại khởi tạo tồn ban đầu cho sản phẩm này.");
		}

		String requestHash = CanonicalRequestHasher.hash(
				ProductOperationType.RETRY_INITIAL_STOCK, productId, "retry", Map.of());
		RetryClaimResult claim = txTemplate.execute(s -> operations.claimOrResumeRetryOperation(
				tenantId, requestKey, requestHash, actorUserId, "product-service", productId));
		if (claim == null) {
			throw ProductException.serviceUnavailable("OPERATION_CLAIM_FAILED", "Không thể khởi tạo khóa thao tác thử lại.");
		}

		if (claim.status() == RetryClaimStatus.REPLAY_SUCCEEDED) {
			InitialStockIntentRecord live = initialStockStore.findByProductId(tenantId, productId).orElse(current);
			return InitialStockStatusView.from(live);
		}

		// D3-01 / D4-03: For both fresh CLAIMED and recovered EXISTING_PROCESSING, inspect live intent state safely
		// without losing boundAttemptVersion or rotating a new attempt on top of an already failed attempt.
		InitialStockIntentRecord liveBeforeAttempt = initialStockStore.findByProductId(tenantId, productId).orElse(current);
		if (liveBeforeAttempt.status() == InitialStockStatus.SUCCEEDED) {
			String opJson = buildSuccessOperationJson(productId);
			txTemplate.executeWithoutResult(s -> operations.markSucceededIfProcessing(tenantId, claim.operationId(), opJson));
			return InitialStockStatusView.from(liveBeforeAttempt);
		}

		AttemptOutcome outcome = executeAttempt(
				tenantId, productId, actorUserId, true, claim.operationId(), claim.boundAttemptVersion());
		InitialStockIntentRecord result = outcome.intent();
		if (outcome.boundAlreadyFailed()) {
			String safeMessage = sanitizeSafeErrorMessage(result.lastErrorCode(), result.lastError());
			return new InitialStockStatusView(
					result.productId(),
					result.intentType(),
					InitialStockStatus.FAILED,
					result.initialQuantity(),
					null,
					safeMessage);
		}
		if (outcome.attempted()) {
			txTemplate.executeWithoutResult(s -> initialStockStore.recordRetryAudit(
					tenantId, productId, actorUserId,
					liveBeforeAttempt.status().name(), liveBeforeAttempt.attemptVersion(), result));
		}

		if (result.status() == InitialStockStatus.SUCCEEDED) {
			String opJson = buildSuccessOperationJson(productId);
			txTemplate.executeWithoutResult(s -> operations.markSucceededIfProcessing(tenantId, claim.operationId(), opJson));
		} else if (result.status() == InitialStockStatus.FAILED) {
			String safeCode = sanitizeErrorCode(result.lastErrorCode());
			String safeMessage = sanitizeSafeErrorMessage(result.lastErrorCode(), result.lastError());
			String failJson = "{\"resourceId\":\"" + productId + "\",\"productId\":\"" + productId
					+ "\",\"attemptVersion\":" + result.attemptVersion()
					+ ",\"errorCode\":\"" + safeCode
					+ "\",\"rejectionClass\":\"DEFINITIVE_BUSINESS_REJECTION\",\"initialStockStatus\":\"FAILED\"}";
			txTemplate.executeWithoutResult(
					s -> operations.markFailedWithSafeResultIfProcessing(tenantId, claim.operationId(), failJson, safeMessage));
		}
		// D3-01 & D3-09D: For RETRY_REQUIRED (transient/uncertain) leave operation_requests in PROCESSING
		// so the caller can safely poll or retry with the same Idempotency-Key.
		return InitialStockStatusView.from(result);
	}

	@Override
	public ProductView tryDispatchAfterCreate(UUID tenantId, UUID productId) {
		try {
			executeAttempt(tenantId, productId, null, false, null, null);
		} catch (RuntimeException ex) {
			// Product is already committed; sweeper or manual retry will recover.
			log.warn("Initial stock post-create dispatch deferred for product {}: {}", productId, ex.getClass().getSimpleName());
		}
		return productStore.findProductViewById(tenantId, productId)
				.orElseThrow(() -> ProductException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm."));
	}

	public int sweepPendingAndRetryableIntents(Instant now) {
		List<PendingIntentKey> candidates = initialStockStore.findRecoverableIntents(
				now, now.minus(PENDING_SWEEP_THRESHOLD), SWEEP_BATCH_SIZE);
		int processed = 0;
		for (PendingIntentKey key : candidates) {
			try {
				ClaimLeaseResult claim = initialStockStore.claimForAttempt(
						key.tenantId(), key.productId(), false, null, now, LEASE_DURATION);
				if (claim.status() == ClaimStatus.CLAIMED) {
					dispatchAndFinalize(claim.intent());
					processed++;
				}
			} catch (RuntimeException ex) {
				// D3-09A: Controlled logging without sensitive payload/SQL/credentials; never abort remaining batch.
				log.warn("Initial stock recovery failed for tenant {} product {}: {}",
						key.tenantId(), key.productId(), ex.getClass().getSimpleName());
			}
		}
		return processed;
	}

	private AttemptOutcome executeAttempt(
			UUID tenantId,
			UUID productId,
			UUID retryActorId,
			boolean manualRetry,
			UUID retryOperationId,
			Long boundAttemptVersion) {
		Instant now = clock.instant();
		// TX1: Claim & commit lease before HTTP.
		ClaimLeaseResult claim = initialStockStore.claimForAttempt(
				tenantId, productId, manualRetry, retryActorId, now, LEASE_DURATION,
				retryOperationId, boundAttemptVersion);
		return switch (claim.status()) {
			case ALREADY_SUCCEEDED -> new AttemptOutcome(claim.intent(), false, false);
			case BOUND_ATTEMPT_ALREADY_FAILED -> new AttemptOutcome(claim.intent(), false, true);
			case IN_PROGRESS -> throw ProductException.inProgress(
					"Yêu cầu khởi tạo tồn ban đầu đang được xử lý bởi tiến trình khác.");
			case SKIPPED_FAILED_FOR_SWEEPER -> new AttemptOutcome(claim.intent(), false, false);
			case CLAIMED -> new AttemptOutcome(dispatchAndFinalize(claim.intent()), true, false);
		};
	}

	private InitialStockIntentRecord dispatchAndFinalize(InitialStockIntentRecord claimed) {
		// V4-02 invariant: HTTP call MUST NEVER run inside an active DB transaction.
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("Inventory HTTP call must not execute inside an active database transaction.");
		}

		// D3-03: Always send the stable attemptActorId bound to this attemptVersion (createdBy for v1, rotating actor for v2+).
		UUID attemptActor = claimed.attemptActorId() != null ? claimed.attemptActorId() : claimed.createdBy();
		ProvisionOutcome outcome = claimed.intentType() == InitialStockIntentType.ZERO_BALANCE_INIT
				? inventoryClient.initializeZeroBalance(claimed.tenantId(), claimed.productId(), claimed.stockInRequestKey())
				: inventoryClient.recordPositiveInitialStock(
						claimed.tenantId(), claimed.productId(), attemptActor,
						claimed.initialQuantity(), claimed.stockInRequestKey());

		if (outcome instanceof ProvisionOutcome.Succeeded succeeded) {
			return finalizeSuccess(claimed, succeeded.voucherId(), true);
		}

		if (outcome instanceof ProvisionOutcome.AlreadyRecorded already) {
			if (hasVerifiedEvidence(
					claimed,
					already.existingVoucherId(),
					already.verifiedTenantId(),
					already.verifiedProductId(),
					already.operationType(),
					already.isInitialStock())) {
				return finalizeSuccess(claimed, already.existingVoucherId(), true);
			}
			// V4-02 / D3-05: Insufficient evidence in 409 body -> reconcile outside TX via authorized internal operation lookup
			ReconcileCheck check = reconcileViaInventoryOperations(claimed);
			if (check.verified()) {
				return finalizeSuccess(claimed, check.voucherId(), true);
			}
			return finalizeFailure(claimed, InitialStockStatus.RETRY_REQUIRED,
					"UNVERIFIED_ALREADY_RECORDED",
					"Inventory báo đã ghi tồn đầu nhưng chưa đủ bằng chứng đối chiếu; cần thử lại.");
		}

		if (outcome instanceof ProvisionOutcome.DefinitiveFailure definitive) {
			return finalizeFailure(claimed, InitialStockStatus.FAILED,
					sanitizeErrorCode(definitive.errorCode()),
					sanitizeSafeErrorMessage(definitive.errorCode(), definitive.message()));
		}

		ProvisionOutcome.TransientFailure transientFailure = (ProvisionOutcome.TransientFailure) outcome;
		return finalizeFailure(claimed, InitialStockStatus.RETRY_REQUIRED,
				sanitizeErrorCode(transientFailure.errorCode()),
				sanitizeSafeErrorMessage(transientFailure.errorCode(), transientFailure.message()));
	}

	private InitialStockIntentRecord finalizeSuccess(
			InitialStockIntentRecord claimed,
			UUID voucherId,
			boolean evidenceVerified) {
		// TX2: Fenced success update
		boolean updated = initialStockStore.recordFencedSuccess(
				claimed.tenantId(),
				claimed.productId(),
				claimed.stockInRequestKey(),
				claimed.attemptVersion(),
				claimed.leaseToken(),
				voucherId);
		if (updated) {
			return initialStockStore.findByProductId(claimed.tenantId(), claimed.productId()).orElse(claimed);
		}

		// V4-02 / D3-05: Late success after lease expired or worker changed (affectedRows == 0).
		InitialStockIntentRecord live = initialStockStore.findByProductId(claimed.tenantId(), claimed.productId())
				.orElse(claimed);
		if (live.status() == InitialStockStatus.SUCCEEDED) {
			return live;
		}
		if (evidenceVerified && (claimed.intentType() == InitialStockIntentType.ZERO_BALANCE_INIT || voucherId != null)) {
			return initialStockStore.forceReconciledSuccess(claimed.tenantId(), claimed.productId(), voucherId);
		}
		ReconcileCheck check = reconcileViaInventoryOperations(claimed);
		if (check.verified()) {
			return initialStockStore.forceReconciledSuccess(claimed.tenantId(), claimed.productId(), check.voucherId());
		}
		return live;
	}

	private InitialStockIntentRecord finalizeFailure(
			InitialStockIntentRecord claimed,
			InitialStockStatus nextStatus,
			String errorCode,
			String errorMessage) {
		Instant nextRetryAt = nextStatus == InitialStockStatus.RETRY_REQUIRED
				? clock.instant().plus(RETRY_BACKOFF)
				: null;
		initialStockStore.recordFencedFailure(
				claimed.tenantId(),
				claimed.productId(),
				claimed.stockInRequestKey(),
				claimed.attemptVersion(),
				claimed.leaseToken(),
				nextStatus,
				nextRetryAt,
				errorCode,
				errorMessage);
		return initialStockStore.findByProductId(claimed.tenantId(), claimed.productId()).orElse(claimed);
	}

	private ReconcileCheck reconcileViaInventoryOperations(InitialStockIntentRecord claimed) {
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("Inventory reconciliation lookup must not execute inside an active DB transaction.");
		}
		String prefix = claimed.intentType() == InitialStockIntentType.ZERO_BALANCE_INIT ? "init0:" : "init-pos:";
		for (long v = claimed.attemptVersion(); v >= 1; v--) {
			String keyToCheck = v == claimed.attemptVersion()
					? claimed.stockInRequestKey()
					: prefix + claimed.productId() + ":v" + v;
			OperationReconcileOutcome res = inventoryClient.lookupOperation(
					claimed.tenantId(), claimed.intentType(), keyToCheck);
			if (res instanceof OperationReconcileOutcome.FoundSucceeded found
					&& hasVerifiedEvidence(
							claimed,
							found.voucherId(),
							found.verifiedTenantId(),
							found.verifiedProductId(),
							found.operationType(),
							found.isInitialStock())) {
				return new ReconcileCheck(true, found.voucherId());
			}
		}
		return new ReconcileCheck(false, null);
	}

	private static boolean hasVerifiedEvidence(
			InitialStockIntentRecord intent,
			UUID voucherId,
			UUID verifiedTenantId,
			UUID verifiedProductId,
			String operationType,
			Boolean isInitialStock) {
		if (!intent.tenantId().equals(verifiedTenantId) || !intent.productId().equals(verifiedProductId)) {
			return false;
		}
		if (intent.intentType() == InitialStockIntentType.ZERO_BALANCE_INIT) {
			return voucherId == null
					&& "INIT_ZERO_BALANCE".equals(operationType)
					&& !Boolean.TRUE.equals(isInitialStock);
		}
		// D3-05: Positive initial stock requires non-null voucherId, INITIAL_STOCK operation type, and explicit isInitialStock=true
		return voucherId != null
				&& "INITIAL_STOCK".equals(operationType)
				&& Boolean.TRUE.equals(isInitialStock);
	}

	private static String buildSuccessOperationJson(UUID productId) {
		return "{\"resourceId\":\"" + productId + "\",\"productId\":\"" + productId
				+ "\",\"initialStockStatus\":\"SUCCEEDED\"}";
	}

	private static String sanitizeErrorCode(String rawCode) {
		if (rawCode == null || rawCode.isBlank()) {
			return "INVENTORY_ERROR";
		}
		String cleaned = rawCode.replaceAll("[^A-Za-z0-9_.-]", "");
		return cleaned.isEmpty() ? "INVENTORY_ERROR" : cleaned.substring(0, Math.min(60, cleaned.length()));
	}

	private static String sanitizeSafeErrorMessage(String code, String rawMessage) {
		String safeCode = sanitizeErrorCode(code);
		return switch (safeCode) {
			case "INVENTORY_UNAVAILABLE", "TIMEOUT" -> "Chưa thể kết nối Inventory Service để ghi nhận tồn ban đầu.";
			case "INITIAL_STOCK_ALREADY_RECORDED" -> "Sản phẩm đã được ghi nhận tồn ban đầu trước đó.";
			case "UNVERIFIED_ALREADY_RECORDED", "INVALID_INVENTORY_RESPONSE", "INVENTORY_LOOKUP_ERROR" ->
				"Chưa đủ bằng chứng xác minh giao dịch tồn ban đầu; cần thử lại.";
			case "INVALID_UNIT", "INVALID_QUANTITY_SCALE", "QUANTITY_OUT_OF_RANGE", "INVALID_DATA", "INVALID_SCALE" ->
				"Dữ liệu sản phẩm không hợp lệ cho khởi tạo tồn ban đầu (" + safeCode + ").";
			case "PRODUCT_NOT_FOUND" -> "Không tìm thấy sản phẩm khi đối chiếu tồn ban đầu.";
			case "PRIOR_RETRY_ATTEMPT_SUPERSEDED" -> "Lần thử lại trước đã thất bại; hãy dùng khóa chống lặp mới để thử lại.";
			case "OPERATION_IN_PROGRESS" -> "Thao tác khởi tạo tồn ban đầu đang được xử lý.";
			case "IDEMPOTENCY_CONFLICT" -> "Xung đột khóa đối chiếu tồn ban đầu.";
			case "INTERNAL_AUTH_REQUIRED", "FORBIDDEN", "UNAUTHORIZED" -> "Lỗi xác thực nội bộ khi kết nối Inventory Service.";
			default -> "Lỗi khởi tạo tồn ban đầu (" + safeCode + "). Vui lòng thử lại hoặc kiểm tra sổ kho.";
		};
	}

	private record AttemptOutcome(InitialStockIntentRecord intent, boolean attempted, boolean boundAlreadyFailed) {
	}

	private record ReconcileCheck(boolean verified, UUID voucherId) {
	}

	public record InitialStockStatusView(
			UUID productId,
			InitialStockIntentType intentType,
			InitialStockStatus status,
			BigDecimal initialQuantity,
			UUID inventoryVoucherId,
			String lastError) {

		public static InitialStockStatusView from(InitialStockIntentRecord record) {
			return new InitialStockStatusView(
					record.productId(),
					record.intentType(),
					record.status(),
					record.initialQuantity(),
					record.inventoryVoucherId(),
					record.lastError());
		}
	}
}
