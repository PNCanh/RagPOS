package com.ragpos.product_service.adapter.out.persistence;

import com.ragpos.product_service.application.policy.RetryInitialStockPermissionPolicy;
import com.ragpos.product_service.application.port.out.OperationLookupStore;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Enforces G1/G3 operation lookup authorization (V2-05, V3-03, D2-02), including fail-closed
 * dynamic permission resolution for RETRY_INITIAL_STOCK based on product_initial_stock_intents.intent_type.
 */
@Component
public class AuthorizingOperationLookupStore implements OperationLookupStore {

	private static final String PRODUCT_MANAGE = "product.manage";

	private final Backend backend;
	private final RetryInitialStockPermissionPolicy retryPolicy;

	public AuthorizingOperationLookupStore(Backend backend, RetryInitialStockPermissionPolicy retryPolicy) {
		this.backend = backend;
		this.retryPolicy = retryPolicy;
	}

	@Override
	public Optional<OperationStatusView> findByKey(
			UUID tenantId,
			String rawOperationType,
			String requestKey,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions) {
		ProductOperationType operationType = ProductOperationType.fromCode(rawOperationType);
		String normalizedKey = OperationRequestSupport.normalizeRequestKey(requestKey);
		Set<String> effectivePermissions = permissions == null ? Set.of() : permissions;

		if (operationType == ProductOperationType.RETRY_INITIAL_STOCK) {
			if (!effectivePermissions.contains(RetryInitialStockPermissionPolicy.PRODUCT_MANAGE)
					&& !effectivePermissions.contains(RetryInitialStockPermissionPolicy.INVENTORY_STOCK_IN)) {
				throw ProductException.forbidden(
						"FORBIDDEN", "Không có quyền tra cứu trạng thái thao tác khởi tạo tồn ban đầu.");
			}
		} else {
			if (!effectivePermissions.contains(PRODUCT_MANAGE)) {
				throw ProductException.forbidden(
						"FORBIDDEN", "Không có quyền tra cứu trạng thái thao tác này.");
			}
		}

		Optional<Backend.RawOperationRow> rowOpt = backend.findOperation(tenantId, operationType, normalizedKey);
		if (rowOpt.isEmpty()) {
			return Optional.empty();
		}

		Backend.RawOperationRow row = rowOpt.get();
		if (!isOwner && (row.actorUserId() == null || !row.actorUserId().equals(actorUserId))) {
			return Optional.empty();
		}

		String liveInitialStockStatus = null;
		if (operationType == ProductOperationType.RETRY_INITIAL_STOCK) {
			// D2-02: Fail-closed when resourceId or intent cannot be resolved; never guess permission.
			if (row.resourceId() == null) {
				throw ProductException.forbidden(
						"FORBIDDEN", "Không xác định được phạm vi quyền cho thao tác khởi tạo tồn ban đầu.");
			}
			Backend.IntentSnapshot intent = backend.findInitialStockIntent(tenantId, row.resourceId())
					.orElseThrow(() -> ProductException.forbidden(
							"FORBIDDEN", "Không xác định được phạm vi quyền cho thao tác khởi tạo tồn ban đầu."));
			String requiredPermission = retryPolicy.requiredPermission(intent.intentType());
			if (!effectivePermissions.contains(requiredPermission)) {
				throw ProductException.forbidden(
						"FORBIDDEN", "Không có quyền tra cứu thao tác khởi tạo tồn ban đầu này.");
			}
			liveInitialStockStatus = intent.status().name();
		} else if (operationType == ProductOperationType.CREATE_PRODUCT && row.resourceId() != null) {
			liveInitialStockStatus = backend.findInitialStockIntent(tenantId, row.resourceId())
					.map(snapshot -> snapshot.status().name())
					.orElse(null);
		}

		return Optional.of(new OperationStatusView(
				operationType.name(),
				normalizedKey,
				row.status(),
				row.resourceId(),
				row.resourceCode(),
				liveInitialStockStatus,
				row.errorCode(),
				row.rejectionClass(),
				row.errorMessage(),
				row.updatedAt()));
	}

	public interface Backend {

		Optional<RawOperationRow> findOperation(UUID tenantId, ProductOperationType type, String requestKey);

		Optional<IntentSnapshot> findInitialStockIntent(UUID tenantId, UUID productId);

		record RawOperationRow(
				UUID actorUserId,
				String status,
				UUID resourceId,
				String resourceCode,
				String errorCode,
				String rejectionClass,
				String errorMessage,
				Instant updatedAt) {
		}

		record IntentSnapshot(InitialStockIntentType intentType, InitialStockStatus status) {
		}
	}
}
