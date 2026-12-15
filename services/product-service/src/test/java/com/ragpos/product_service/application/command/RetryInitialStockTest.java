package com.ragpos.product_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.ragpos.product_service.application.port.out.InventoryProvisionClient;
import com.ragpos.product_service.application.port.out.InventoryProvisionClient.OperationReconcileOutcome;
import com.ragpos.product_service.application.port.out.InventoryProvisionClient.ProvisionOutcome;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.RejectionClass;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class RetryInitialStockTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID ownerActorId = UUID.randomUUID();
	private final UUID staffActorId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();
	private final Instant fixedNow = Instant.parse("2026-12-14T10:00:00Z");

	private final InitialStockStore store = mock(InitialStockStore.class);
	private final InventoryProvisionClient inventoryClient = mock(InventoryProvisionClient.class);
	private final JdbcProductStore productStore = mock(JdbcProductStore.class);
	private final OperationRequestSupport operations = mock(OperationRequestSupport.class);
	private final TransactionTemplate txTemplate = new TransactionTemplate() {
		@Override
		public <T> T execute(TransactionCallback<T> action) {
			return action.doInTransaction(new SimpleTransactionStatus());
		}

		@Override
		public void executeWithoutResult(java.util.function.Consumer<TransactionStatus> action) {
			action.accept(new SimpleTransactionStatus());
		}
	};
	private final RetryInitialStock service = new RetryInitialStock(
			store, inventoryClient, new RetryInitialStockPermissionPolicy(),
			productStore, operations, txTemplate, Clock.fixed(fixedNow, ZoneOffset.UTC));

	@BeforeEach
	void setUpDefaultOpClaim() {
		lenient().when(operations.claimOrResumeRetryOperation(
						eq(tenantId), any(), any(), any(), eq("product-service"), eq(productId)))
				.thenAnswer(inv -> new RetryClaimResult(RetryClaimStatus.CLAIMED, UUID.randomUUID(), null));
	}

	@Test
	void rejectsMissingBlankOrOverlongIdempotencyKeyAndEnforcesXnAuth06Permissions() {
		// D3-02: Idempotency-Key always required
		ProductException missing = assertThrows(ProductException.class, () -> service.retryForProduct(
				tenantId, ownerActorId, Set.of("product.manage", "inventory.stock_in"), productId, null));
		assertEquals("MISSING_IDEMPOTENCY_KEY", missing.code());

		ProductException blank = assertThrows(ProductException.class, () -> service.retryForProduct(
				tenantId, ownerActorId, Set.of("product.manage", "inventory.stock_in"), productId, "   "));
		assertEquals("MISSING_IDEMPOTENCY_KEY", blank.code());

		ProductException tooLong = assertThrows(ProductException.class, () -> service.retryForProduct(
				tenantId, ownerActorId, Set.of("product.manage", "inventory.stock_in"), productId, "x".repeat(129)));
		assertEquals("INVALID_IDEMPOTENCY_KEY", tooLong.code());

		InitialStockIntentRecord zeroIntent = intent(
				InitialStockIntentType.ZERO_BALANCE_INIT, InitialStockStatus.RETRY_REQUIRED,
				"init0:" + productId + ":v1", 1L, BigDecimal.ZERO, null, null, ownerActorId);
		when(store.findByProductId(tenantId, productId)).thenReturn(Optional.of(zeroIntent));

		// XN-AUTH-06 approved: warehouse staff without product.manage cannot retry ZERO_BALANCE_INIT
		ProductException whDenied = assertThrows(ProductException.class, () -> service.retryForProduct(
				tenantId, staffActorId, Set.of("inventory.stock_in"), productId, "k-zero-1"));
		assertEquals(HttpStatus.FORBIDDEN, whDenied.status());
		assertEquals(RejectionClass.AUTH_OR_PERMISSION, whDenied.rejectionClass());

		// Positive intent rejects manager with only product.manage
		InitialStockIntentRecord posIntent = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.FAILED,
				"init-pos:" + productId + ":v1", 1L, new BigDecimal("5"), null, null, ownerActorId);
		when(store.findByProductId(tenantId, productId)).thenReturn(Optional.of(posIntent));

		ProductException mgrDenied = assertThrows(ProductException.class, () -> service.retryForProduct(
				tenantId, ownerActorId, Set.of("product.manage"), productId, "k-pos-1"));
		assertEquals(HttpStatus.FORBIDDEN, mgrDenied.status());
	}

	@Test
	void rejectsConcurrentRetryWhileLeaseActiveAndBlocksAutoSweepOnFailed() {
		InitialStockIntentRecord activeLease = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.PENDING,
				"init-pos:" + productId + ":v1", 1L, new BigDecimal("5"), UUID.randomUUID(), null, ownerActorId);
		when(store.findByProductId(tenantId, productId)).thenReturn(Optional.of(activeLease));
		when(store.claimForAttempt(eq(tenantId), eq(productId), eq(true), eq(staffActorId), eq(fixedNow), any(), any(), any()))
				.thenReturn(new ClaimLeaseResult(ClaimStatus.IN_PROGRESS, activeLease));

		ProductException inProgress = assertThrows(ProductException.class, () -> service.retryForProduct(
				tenantId, staffActorId, Set.of("inventory.stock_in"), productId, "k-inprog"));
		assertEquals(HttpStatus.CONFLICT, inProgress.status());
		assertEquals(RejectionClass.IN_PROGRESS, inProgress.rejectionClass());
		// D3-01: Must NOT mark operation_requests FAILED when IN_PROGRESS
		verify(operations, never()).markFailedWithSafeResultIfProcessing(any(), any(), any(), any());
		verify(operations, never()).markFailed(any(), any(), any());

		when(store.findRecoverableIntents(eq(fixedNow), any(), eq(50))).thenReturn(List.of());
		assertEquals(0, service.sweepPendingAndRetryableIntents(fixedNow));
	}

	@Test
	void d301ResumesStaleProcessingOpAndCompletesWithoutDuplicateCallWhenIntentAlreadySucceeded() {
		UUID opId = UUID.randomUUID();
		UUID voucherId = UUID.randomUUID();
		InitialStockIntentRecord alreadySucceeded = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.SUCCEEDED,
				"init-pos:" + productId + ":v1", 1L, new BigDecimal("5"), null, voucherId, ownerActorId);

		when(operations.claimOrResumeRetryOperation(
				tenantId, "k-crashed", CanonicalRequestHasher.hash(
						com.ragpos.product_service.domain.model.ProductOperationType.RETRY_INITIAL_STOCK,
						productId, "retry", java.util.Map.of()),
				staffActorId, "product-service", productId))
				.thenReturn(new RetryClaimResult(RetryClaimStatus.EXISTING_PROCESSING, opId, null));
		when(store.findByProductId(tenantId, productId)).thenReturn(Optional.of(alreadySucceeded));

		var view = service.retryForProduct(tenantId, staffActorId, Set.of("inventory.stock_in"), productId, "k-crashed");
		assertEquals(InitialStockStatus.SUCCEEDED, view.status());
		assertEquals(voucherId, view.inventoryVoucherId());
		verify(inventoryClient, never()).recordPositiveInitialStock(any(), any(), any(), any(), any());
		verify(operations).markSucceededIfProcessing(eq(tenantId), eq(opId), any());
	}

	@Test
	void d303KeepsAttemptActorIdStableAcrossManualRetryAndSchedulerTakeover() {
		UUID lease2 = UUID.randomUUID();
		UUID voucherId = UUID.randomUUID();
		// Owner A created v1, then Staff B rotated to v2 -> attemptActorId is staffActorId, NOT ownerActorId
		InitialStockIntentRecord claimedV2ByStaff = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.PENDING,
				"init-pos:" + productId + ":v2", 2L, new BigDecimal("5"), lease2, null, staffActorId);
		InitialStockIntentRecord succeeded = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.SUCCEEDED,
				"init-pos:" + productId + ":v2", 2L, new BigDecimal("5"), null, voucherId, staffActorId);

		when(store.findRecoverableIntents(eq(fixedNow), any(), eq(50)))
				.thenReturn(List.of(new InitialStockStore.PendingIntentKey(tenantId, productId)));
		when(store.claimForAttempt(eq(tenantId), eq(productId), eq(false), eq(null), eq(fixedNow), any()))
				.thenReturn(new ClaimLeaseResult(ClaimStatus.CLAIMED, claimedV2ByStaff));
		when(inventoryClient.recordPositiveInitialStock(tenantId, productId, staffActorId, new BigDecimal("5"), "init-pos:" + productId + ":v2"))
				.thenReturn(new ProvisionOutcome.Succeeded(voucherId));
		when(store.recordFencedSuccess(tenantId, productId, "init-pos:" + productId + ":v2", 2L, lease2, voucherId))
				.thenReturn(true);
		when(store.findByProductId(tenantId, productId)).thenReturn(Optional.of(succeeded));

		assertEquals(1, service.sweepPendingAndRetryableIntents(fixedNow));
		verify(inventoryClient).recordPositiveInitialStock(tenantId, productId, staffActorId, new BigDecimal("5"), "init-pos:" + productId + ":v2");
		verify(inventoryClient, never()).recordPositiveInitialStock(any(), any(), eq(ownerActorId), any(), any());
	}

	@Test
	void reconcilesLateSuccessWhenLeaseExpiredWithoutLosingCommittedVoucher() {
		UUID lease1 = UUID.randomUUID();
		UUID voucherId = UUID.randomUUID();
		InitialStockIntentRecord claimedV1 = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.PENDING,
				"init-pos:" + productId + ":v1", 1L, new BigDecimal("5"), lease1, null, ownerActorId);
		InitialStockIntentRecord worker2Active = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.PENDING,
				"init-pos:" + productId + ":v1", 1L, new BigDecimal("5"), UUID.randomUUID(), null, ownerActorId);
		InitialStockIntentRecord reconciled = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.SUCCEEDED,
				"init-pos:" + productId + ":v1", 1L, new BigDecimal("5"), null, voucherId, ownerActorId);

		when(store.findByProductId(tenantId, productId))
				.thenReturn(Optional.of(claimedV1))
				.thenReturn(Optional.of(claimedV1))
				.thenReturn(Optional.of(worker2Active));
		when(store.claimForAttempt(eq(tenantId), eq(productId), eq(true), eq(staffActorId), eq(fixedNow), any(), any(), any()))
				.thenReturn(new ClaimLeaseResult(ClaimStatus.CLAIMED, claimedV1));
		when(inventoryClient.recordPositiveInitialStock(tenantId, productId, ownerActorId, new BigDecimal("5"), claimedV1.stockInRequestKey()))
				.thenAnswer(inv -> {
					assertEquals(false, TransactionSynchronizationManager.isActualTransactionActive());
					return new ProvisionOutcome.Succeeded(voucherId);
				});
		when(store.recordFencedSuccess(tenantId, productId, claimedV1.stockInRequestKey(), 1L, lease1, voucherId))
				.thenReturn(false);
		when(store.forceReconciledSuccess(tenantId, productId, voucherId)).thenReturn(reconciled);

		var view = service.retryForProduct(tenantId, staffActorId, Set.of("inventory.stock_in"), productId, "k-late-1");
		assertEquals(InitialStockStatus.SUCCEEDED, view.status());
		assertEquals(voucherId, view.inventoryVoucherId());
		verify(store).forceReconciledSuccess(tenantId, productId, voucherId);
	}

	@Test
	void verifiesEvidenceOnAlreadyRecordedAndReconcilesPreviousKeyV1OutsideTxPerV402() {
		UUID lease2 = UUID.randomUUID();
		UUID voucherFromV1 = UUID.randomUUID();
		String keyV1 = "init-pos:" + productId + ":v1";
		String keyV2 = "init-pos:" + productId + ":v2";

		InitialStockIntentRecord claimedV2 = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.PENDING,
				keyV2, 2L, new BigDecimal("5"), lease2, null, staffActorId);
		InitialStockIntentRecord succeeded = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.SUCCEEDED,
				keyV2, 2L, new BigDecimal("5"), null, voucherFromV1, staffActorId);

		when(store.findByProductId(tenantId, productId))
				.thenReturn(Optional.of(claimedV2))
				.thenReturn(Optional.of(claimedV2))
				.thenReturn(Optional.of(succeeded));
		when(store.claimForAttempt(eq(tenantId), eq(productId), eq(true), eq(staffActorId), eq(fixedNow), any(), any(), any()))
				.thenReturn(new ClaimLeaseResult(ClaimStatus.CLAIMED, claimedV2));

		when(inventoryClient.recordPositiveInitialStock(tenantId, productId, staffActorId, new BigDecimal("5"), keyV2))
				.thenReturn(new ProvisionOutcome.AlreadyRecorded(null, null, null, null, null));

		when(inventoryClient.lookupOperation(tenantId, InitialStockIntentType.POSITIVE_INITIAL_STOCK, keyV2))
				.thenReturn(new OperationReconcileOutcome.NotFoundOrInProgress());
		when(inventoryClient.lookupOperation(tenantId, InitialStockIntentType.POSITIVE_INITIAL_STOCK, keyV1))
				.thenReturn(new OperationReconcileOutcome.FoundSucceeded(voucherFromV1, tenantId, productId, "INITIAL_STOCK", true));
		when(store.recordFencedSuccess(tenantId, productId, keyV2, 2L, lease2, voucherFromV1)).thenReturn(true);

		var view = service.retryForProduct(tenantId, staffActorId, Set.of("inventory.stock_in"), productId, "k-rec-v2");
		assertEquals(InitialStockStatus.SUCCEEDED, view.status());
		assertEquals(voucherFromV1, view.inventoryVoucherId());
	}

	@Test
	void doesNotFakeSucceededWhen409AlreadyRecordedHasWrongTenantOrMissingEvidence() {
		UUID lease1 = UUID.randomUUID();
		String keyV1 = "init-pos:" + productId + ":v1";
		InitialStockIntentRecord claimed = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.PENDING,
				keyV1, 1L, new BigDecimal("5"), lease1, null, ownerActorId);
		InitialStockIntentRecord retryRequired = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.RETRY_REQUIRED,
				keyV1, 1L, new BigDecimal("5"), null, null, ownerActorId);

		when(store.findByProductId(tenantId, productId))
				.thenReturn(Optional.of(claimed))
				.thenReturn(Optional.of(claimed))
				.thenReturn(Optional.of(retryRequired));
		when(store.claimForAttempt(eq(tenantId), eq(productId), eq(true), eq(staffActorId), eq(fixedNow), any(), any(), any()))
				.thenReturn(new ClaimLeaseResult(ClaimStatus.CLAIMED, claimed));
		when(inventoryClient.recordPositiveInitialStock(tenantId, productId, ownerActorId, new BigDecimal("5"), keyV1))
				.thenReturn(new ProvisionOutcome.AlreadyRecorded(UUID.randomUUID(), UUID.randomUUID(), productId, "INITIAL_STOCK", true));
		when(inventoryClient.lookupOperation(tenantId, InitialStockIntentType.POSITIVE_INITIAL_STOCK, keyV1))
				.thenReturn(new OperationReconcileOutcome.Unavailable("TIMEOUT", "Timeout"));
		when(store.recordFencedFailure(eq(tenantId), eq(productId), eq(keyV1), eq(1L), eq(lease1),
				eq(InitialStockStatus.RETRY_REQUIRED), any(), eq("UNVERIFIED_ALREADY_RECORDED"), any()))
				.thenReturn(true);

		var view = service.retryForProduct(tenantId, staffActorId, Set.of("inventory.stock_in"), productId, "k-unver-409");
		assertEquals(InitialStockStatus.RETRY_REQUIRED, view.status());
		verify(store, never()).recordFencedSuccess(any(), any(), any(), eq(1L), any(), any());
		verify(store, never()).forceReconciledSuccess(any(), any(), any());
		// RETRY_REQUIRED leaves operation_requests PROCESSING (neither SUCCEEDED nor FAILED)
		verify(operations, never()).markSucceededIfProcessing(any(), any(), any());
		verify(operations, never()).markFailedWithSafeResultIfProcessing(any(), any(), any(), any());
	}

	@Test
	void staleErrorDoesNotOverwriteAlreadySucceededIntent() {
		UUID lease1 = UUID.randomUUID();
		UUID voucherId = UUID.randomUUID();
		String keyV1 = "init-pos:" + productId + ":v1";
		InitialStockIntentRecord claimed = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.PENDING,
				keyV1, 1L, new BigDecimal("5"), lease1, null, ownerActorId);
		InitialStockIntentRecord alreadySucceeded = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.SUCCEEDED,
				keyV1, 1L, new BigDecimal("5"), null, voucherId, ownerActorId);

		when(store.findByProductId(tenantId, productId))
				.thenReturn(Optional.of(claimed))
				.thenReturn(Optional.of(claimed))
				.thenReturn(Optional.of(alreadySucceeded));
		when(store.claimForAttempt(eq(tenantId), eq(productId), eq(true), eq(staffActorId), eq(fixedNow), any(), any(), any()))
				.thenReturn(new ClaimLeaseResult(ClaimStatus.CLAIMED, claimed));
		when(inventoryClient.recordPositiveInitialStock(tenantId, productId, ownerActorId, new BigDecimal("5"), keyV1))
				.thenReturn(new ProvisionOutcome.TransientFailure("TIMEOUT", "Timed out"));
		when(store.recordFencedFailure(eq(tenantId), eq(productId), eq(keyV1), eq(1L), eq(lease1),
				eq(InitialStockStatus.RETRY_REQUIRED), any(), eq("TIMEOUT"), any()))
				.thenReturn(false);

		var view = service.retryForProduct(tenantId, staffActorId, Set.of("inventory.stock_in"), productId, "k-stale-err");
		assertEquals(InitialStockStatus.SUCCEEDED, view.status());
		assertEquals(voucherId, view.inventoryVoucherId());
	}

	@Test
	void d403DoesNotAutoRotateAttemptOrVerifyWrongOpTypeEvidence() {
		UUID opId = UUID.randomUUID();
		InitialStockIntentRecord failedV1 = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.FAILED,
				"init-pos:" + productId + ":v1", 1L, new BigDecimal("5"), null, null, ownerActorId);
		when(operations.claimOrResumeRetryOperation(eq(tenantId), eq("k-bound-fail"), any(), eq(staffActorId), eq("product-service"), eq(productId)))
				.thenReturn(new RetryClaimResult(RetryClaimStatus.EXISTING_PROCESSING, opId, "{\"attemptVersion\":1}", 1L));
		when(store.findByProductId(tenantId, productId)).thenReturn(Optional.of(failedV1));
		when(store.claimForAttempt(eq(tenantId), eq(productId), eq(true), eq(staffActorId), eq(fixedNow), any(), eq(opId), eq(1L)))
				.thenReturn(new ClaimLeaseResult(ClaimStatus.BOUND_ATTEMPT_ALREADY_FAILED, failedV1));

		var res = service.retryForProduct(tenantId, staffActorId, Set.of("inventory.stock_in"), productId, "k-bound-fail");
		assertEquals(InitialStockStatus.FAILED, res.status());
		verify(inventoryClient, never()).recordPositiveInitialStock(any(), any(), any(), any(), any());

		// D3-05: AlreadyRecorded with STOCK_IN instead of INITIAL_STOCK must NOT be accepted
		UUID lease2 = UUID.randomUUID();
		InitialStockIntentRecord claimedV2 = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.PENDING,
				"init-pos:" + productId + ":v2", 2L, new BigDecimal("5"), lease2, null, staffActorId);
		InitialStockIntentRecord retryRequired = intent(
				InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.RETRY_REQUIRED,
				"init-pos:" + productId + ":v2", 2L, new BigDecimal("5"), null, null, staffActorId);
		UUID op2 = UUID.randomUUID();
		when(operations.claimOrResumeRetryOperation(eq(tenantId), eq("k-wrong-op"), any(), eq(staffActorId), eq("product-service"), eq(productId)))
				.thenReturn(new RetryClaimResult(RetryClaimStatus.CLAIMED, op2, null, null));
		when(store.findByProductId(tenantId, productId))
				.thenReturn(Optional.of(claimedV2), Optional.of(claimedV2), Optional.of(retryRequired));
		when(store.claimForAttempt(eq(tenantId), eq(productId), eq(true), eq(staffActorId), eq(fixedNow), any(), eq(op2), any()))
				.thenReturn(new ClaimLeaseResult(ClaimStatus.CLAIMED, claimedV2));
		when(inventoryClient.recordPositiveInitialStock(tenantId, productId, staffActorId, new BigDecimal("5"), "init-pos:" + productId + ":v2"))
				.thenReturn(new ProvisionOutcome.AlreadyRecorded(UUID.randomUUID(), tenantId, productId, "STOCK_IN", true));
		when(inventoryClient.lookupOperation(eq(tenantId), eq(InitialStockIntentType.POSITIVE_INITIAL_STOCK), any()))
				.thenReturn(new OperationReconcileOutcome.NotFoundOrInProgress());

		var wrongOpView = service.retryForProduct(tenantId, staffActorId, Set.of("inventory.stock_in"), productId, "k-wrong-op");
		assertEquals(InitialStockStatus.RETRY_REQUIRED, wrongOpView.status());
		verify(store, never()).recordFencedSuccess(any(), any(), any(), any(Long.class), any(), any());
	}

	private InitialStockIntentRecord intent(
			InitialStockIntentType type,
			InitialStockStatus status,
			String key,
			long attemptVersion,
			BigDecimal qty,
			UUID leaseToken,
			UUID voucherId,
			UUID attemptActorId) {
		return new InitialStockIntentRecord(
				productId, tenantId, type, "create-k", key, attemptVersion, qty,
				status, voucherId, 1, leaseToken, leaseToken == null ? null : fixedNow.plusSeconds(30),
				null, null, null, attemptActorId, ownerActorId, fixedNow, fixedNow);
	}
}
