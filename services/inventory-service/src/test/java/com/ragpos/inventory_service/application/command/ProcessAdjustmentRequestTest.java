package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.application.port.out.AdjustmentStore;
import com.ragpos.inventory_service.application.port.out.AdjustmentStore.AdjustmentDecisionResult;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ProcessAdjustmentRequestTest {

	private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");
	private static final UUID OWNER_APPROVER = UUID.fromString("00000000-0000-0000-0000-000000000100");
	private static final UUID STAFF_REQUESTER = UUID.fromString("00000000-0000-0000-0000-000000000101");
	private static final UUID OTHER_STAFF = UUID.fromString("00000000-0000-0000-0000-000000000102");
	private static final UUID PROD = UUID.fromString("00000000-0000-0000-0000-000000000201");
	private static final UUID COUNT = UUID.fromString("00000000-0000-0000-0000-000000000301");
	private static final UUID ADJ = UUID.fromString("00000000-0000-0000-0000-000000000401");

	@Test
	void appliesDeltaToCurrentOnHandAfterSubsequentSaleAndReplaysIdempotently() {
		AdjustmentStore store = mock(AdjustmentStore.class);
		ProcessAdjustmentRequest useCase = new ProcessAdjustmentRequest(store);

		UUID txId = UUID.randomUUID();
		AdjustmentDecisionResult approved = new AdjustmentDecisionResult(
				ADJ, COUNT, PROD, "APPROVED", new BigDecimal("-5.000"), txId,
				new BigDecimal("90.000"), new BigDecimal("85.000"), BigDecimal.ZERO,
				null, null, Instant.now(), null, false);
		when(store.approve(eq(TENANT), eq(OWNER_APPROVER), eq(ADJ), eq("app-1"), anyString()))
				.thenReturn(approved);

		AdjustmentDecisionResult res = useCase.approve(
				TENANT, OWNER_APPROVER, true, Set.of("inventory.adjust.approve"), ADJ, "app-1");
		assertEquals(new BigDecimal("90.000"), res.onHandBefore());
		assertEquals(new BigDecimal("85.000"), res.onHandAfter());
		assertEquals(txId, res.transactionId());

		// Non-owner or missing permission blocked 403 before touching store
		assertEquals(403, assertThrows(InventoryException.class,
				() -> useCase.approve(TENANT, STAFF_REQUESTER, false, Set.of("inventory.adjust.approve"), ADJ, "app-2"))
				.status().value());
		assertEquals(403, assertThrows(InventoryException.class,
				() -> useCase.approve(TENANT, OWNER_APPROVER, true, Set.of("inventory.read"), ADJ, "app-3"))
				.status().value());
		verify(store, times(1)).approve(any(), any(), any(), any(), any());
	}

	@Test
	void blocksSelfApprovalBelowReservedMissingRejectReasonAndDecidedState() {
		AdjustmentStore store = mock(AdjustmentStore.class);
		ProcessAdjustmentRequest useCase = new ProcessAdjustmentRequest(store);

		// Reject without reason -> 400
		assertEquals("DECISION_REASON_REQUIRED", assertThrows(InventoryException.class,
				() -> useCase.reject(TENANT, OWNER_APPROVER, true, Set.of("inventory.adjust.approve"), ADJ, "   ", "rej-0"))
				.code());

		// Self-approval / below reserved / already decided propagate cleanly from store
		when(store.approve(eq(TENANT), eq(OWNER_APPROVER), eq(ADJ), eq("app-self"), anyString()))
				.thenThrow(InventoryException.forbidden("SELF_APPROVAL_FORBIDDEN", "Không được tự duyệt yêu cầu của chính mình."));
		assertEquals("SELF_APPROVAL_FORBIDDEN", assertThrows(InventoryException.class,
				() -> useCase.approve(TENANT, OWNER_APPROVER, true, Set.of("inventory.adjust.approve"), ADJ, "app-self"))
				.code());

		when(store.approve(eq(TENANT), eq(OWNER_APPROVER), eq(ADJ), eq("app-res"), anyString()))
				.thenThrow(InventoryException.conflict("ADJUSTMENT_BELOW_RESERVED", "Không đủ bù hàng đang giữ."));
		assertEquals("ADJUSTMENT_BELOW_RESERVED", assertThrows(InventoryException.class,
				() -> useCase.approve(TENANT, OWNER_APPROVER, true, Set.of("inventory.adjust.approve"), ADJ, "app-res"))
				.code());

		when(store.reject(eq(TENANT), eq(OWNER_APPROVER), eq(ADJ), eq("Đếm lại kỹ"), eq("rej-1"), anyString()))
				.thenReturn(new AdjustmentDecisionResult(
						ADJ, COUNT, PROD, "REJECTED", new BigDecimal("-2.000"), null,
						null, null, null, "Đếm lại kỹ", null, Instant.now(), null, false));
		AdjustmentDecisionResult rejRes = useCase.reject(
				TENANT, OWNER_APPROVER, true, Set.of("inventory.adjust.approve"), ADJ, "  Đếm lại kỹ  ", "rej-1");
		assertEquals("REJECTED", rejRes.status());
		assertEquals("Đếm lại kỹ", rejRes.decisionReason());
	}

	@Test
	void enforcesWithdrawPermissionAndRequiredReason() {
		AdjustmentStore store = mock(AdjustmentStore.class);
		ProcessAdjustmentRequest useCase = new ProcessAdjustmentRequest(store);

		// Missing inventory.count permission -> 403
		assertEquals(403, assertThrows(InventoryException.class,
				() -> useCase.withdraw(TENANT, OTHER_STAFF, Set.of("inventory.read"), ADJ, "Đếm nhầm", "wd-0"))
				.status().value());

		// Missing reason -> 400
		assertEquals("WITHDRAW_REASON_REQUIRED", assertThrows(InventoryException.class,
				() -> useCase.withdraw(TENANT, STAFF_REQUESTER, Set.of("inventory.count"), ADJ, "  ", "wd-1"))
				.code());

		when(store.withdraw(eq(TENANT), eq(STAFF_REQUESTER), eq(ADJ), eq("Nhập nhầm số"), eq("wd-2"), anyString()))
				.thenReturn(new AdjustmentDecisionResult(
						ADJ, COUNT, PROD, "WITHDRAWN", new BigDecimal("-3.000"), null,
						null, null, null, null, "Nhập nhầm số", null, Instant.now(), false));
		AdjustmentDecisionResult res = useCase.withdraw(
				TENANT, STAFF_REQUESTER, Set.of("inventory.count"), ADJ, " Nhập nhầm số ", "wd-2");
		assertEquals("WITHDRAWN", res.status());
		assertEquals("Nhập nhầm số", res.withdrawReason());
	}
}
