package com.ragpos.product_service.adapter.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.product_service.application.policy.RetryInitialStockPermissionPolicy;
import com.ragpos.product_service.application.port.out.OperationLookupStore;
import com.ragpos.product_service.application.port.out.OperationLookupStore.OperationStatusView;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import com.ragpos.product_service.domain.model.RejectionClass;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class OperationLookupAuthorizationTest {

	private final UUID tenantA = UUID.randomUUID();
	private final UUID tenantB = UUID.randomUUID();
	private final UUID ownerA = UUID.randomUUID();
	private final UUID ownerB = UUID.randomUUID();
	private final UUID manager1 = UUID.randomUUID();
	private final UUID manager2 = UUID.randomUUID();
	private final UUID warehouseStaff1 = UUID.randomUUID();

	@Test
	void enforcesPermissionActorTenantAndDynamicRetryInitialStockScope() {
		UUID prod1 = UUID.randomUUID();
		UUID prodPos = UUID.randomUUID();
		UUID prodZero = UUID.randomUUID();

		InMemoryLookupBackend backend = new InMemoryLookupBackend();
		backend.putOperation(tenantA, ProductOperationType.CREATE_PRODUCT, "k1",
				new OperationRecord(manager1, "SUCCEEDED", prod1, "SP000001", null, null, null, Instant.now()));
		backend.putIntent(tenantA, prod1, InitialStockIntentType.ZERO_BALANCE_INIT, InitialStockStatus.SUCCEEDED);

		backend.putOperation(tenantA, ProductOperationType.RETRY_INITIAL_STOCK, "k2",
				new OperationRecord(warehouseStaff1, "SUCCEEDED", prodPos, "SP000002", null, null, null, Instant.now()));
		backend.putIntent(tenantA, prodPos, InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.SUCCEEDED);

		backend.putOperation(tenantA, ProductOperationType.RETRY_INITIAL_STOCK, "k3",
				new OperationRecord(manager1, "SUCCEEDED", prodZero, "SP000003", null, null, null, Instant.now()));
		backend.putIntent(tenantA, prodZero, InitialStockIntentType.ZERO_BALANCE_INIT, InitialStockStatus.RETRY_REQUIRED);

		OperationLookupStore store = new AuthorizingOperationLookupStore(backend, new RetryInitialStockPermissionPolicy());

		// manager2 in same tenant cannot see manager1's operation
		assertTrue(store.findByKey(tenantA, "CREATE_PRODUCT", "k1", manager2, false, Set.of("product.manage")).isEmpty());

		// ownerA in same tenant sees k1 with live initialStockStatus
		OperationStatusView ownerView = store.findByKey(
				tenantA, "CREATE_PRODUCT", "k1", ownerA, true, Set.of("product.manage")).orElseThrow();
		assertEquals(prod1, ownerView.resourceId());
		assertEquals("SUCCEEDED", ownerView.initialStockStatus());

		// ownerB in other tenant cannot see k1
		assertTrue(store.findByKey(tenantB, "CREATE_PRODUCT", "k1", ownerB, true, Set.of("product.manage")).isEmpty());

		// warehouseStaff1 (only inventory.stock_in) can view POSITIVE_INITIAL_STOCK retry k2
		OperationStatusView posView = store.findByKey(
				tenantA, "RETRY_INITIAL_STOCK", "k2", warehouseStaff1, false, Set.of("inventory.stock_in")).orElseThrow();
		assertEquals(prodPos, posView.resourceId());
		assertEquals("SUCCEEDED", posView.initialStockStatus());

		// warehouseStaff1 cannot view ZERO_BALANCE_INIT retry k3 (provisional XN-AUTH-06: product.manage)
		ProductException whZeroDenied = assertThrows(ProductException.class, () -> store.findByKey(
				tenantA, "RETRY_INITIAL_STOCK", "k3", ownerA, true, Set.of("inventory.stock_in")));
		assertEquals(HttpStatus.FORBIDDEN, whZeroDenied.status());
		assertEquals(RejectionClass.AUTH_OR_PERMISSION, whZeroDenied.rejectionClass());

		// manager1 (only product.manage) cannot view POSITIVE_INITIAL_STOCK retry k2
		ProductException mgrPosDenied = assertThrows(ProductException.class, () -> store.findByKey(
				tenantA, "RETRY_INITIAL_STOCK", "k2", ownerA, true, Set.of("product.manage")));
		assertEquals(HttpStatus.FORBIDDEN, mgrPosDenied.status());

		// user with revoked product.manage cannot view own CREATE_PRODUCT k1
		ProductException revoked = assertThrows(ProductException.class, () -> store.findByKey(
				tenantA, "CREATE_PRODUCT", "k1", manager1, false, Set.of("product.read")));
		assertEquals(HttpStatus.FORBIDDEN, revoked.status());

		// unknown operation type rejected with 400
		ProductException unknown = assertThrows(ProductException.class, () -> store.findByKey(
				tenantA, "TOGGLE_STATUS", "k1", ownerA, true, Set.of("product.manage")));
		assertEquals(HttpStatus.BAD_REQUEST, unknown.status());
		assertEquals("INVALID_OPERATION_TYPE", unknown.code());

		// D2-02: PROCESSING retry operation with null resourceId or missing intent MUST fail-closed (403)
		backend.putOperation(tenantA, ProductOperationType.RETRY_INITIAL_STOCK, "k-null-res",
				new OperationRecord(manager1, "PROCESSING", null, null, null, null, null, Instant.now()));
		ProductException nullResDenied = assertThrows(ProductException.class, () -> store.findByKey(
				tenantA, "RETRY_INITIAL_STOCK", "k-null-res", manager1, false, Set.of("product.manage", "inventory.stock_in")));
		assertEquals(HttpStatus.FORBIDDEN, nullResDenied.status());
		assertEquals(RejectionClass.AUTH_OR_PERMISSION, nullResDenied.rejectionClass());

		UUID missingIntentProd = UUID.randomUUID();
		backend.putOperation(tenantA, ProductOperationType.RETRY_INITIAL_STOCK, "k-no-intent",
				new OperationRecord(manager1, "PROCESSING", missingIntentProd, null, null, null, null, Instant.now()));
		ProductException noIntentDenied = assertThrows(ProductException.class, () -> store.findByKey(
				tenantA, "RETRY_INITIAL_STOCK", "k-no-intent", ownerA, true, Set.of("product.manage", "inventory.stock_in")));
		assertEquals(HttpStatus.FORBIDDEN, noIntentDenied.status());
	}

	private record OperationRecord(
			UUID actorUserId,
			String status,
			UUID resourceId,
			String resourceCode,
			String errorCode,
			String rejectionClass,
			String errorMessage,
			Instant updatedAt) {
	}

	private static final class InMemoryLookupBackend implements AuthorizingOperationLookupStore.Backend {
		private final Map<String, OperationRecord> ops = new HashMap<>();
		private final Map<String, IntentSnapshot> intents = new HashMap<>();

		void putOperation(UUID tenantId, ProductOperationType type, String key, OperationRecord record) {
			ops.put(tenantId + ":" + type.name() + ":" + key, record);
		}

		void putIntent(UUID tenantId, UUID productId, InitialStockIntentType type, InitialStockStatus status) {
			intents.put(tenantId + ":" + productId, new IntentSnapshot(type, status));
		}

		@Override
		public Optional<RawOperationRow> findOperation(UUID tenantId, ProductOperationType type, String requestKey) {
			OperationRecord r = ops.get(tenantId + ":" + type.name() + ":" + requestKey);
			if (r == null) {
				return Optional.empty();
			}
			return Optional.of(new RawOperationRow(
					r.actorUserId(), r.status(), r.resourceId(), r.resourceCode(),
					r.errorCode(), r.rejectionClass(), r.errorMessage(), r.updatedAt()));
		}

		@Override
		public Optional<IntentSnapshot> findInitialStockIntent(UUID tenantId, UUID productId) {
			return Optional.ofNullable(intents.get(tenantId + ":" + productId));
		}
	}
}
