package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.application.port.out.ReturnIncidentLinkPort;
import com.ragpos.inventory_service.application.port.out.StockCountStore;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountPreviewResult;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSessionView;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSubmissionResult;
import com.ragpos.inventory_service.application.port.out.StockCountStore.PreviewOutcome;
import com.ragpos.inventory_service.application.port.out.StockCountStore.SessionProductMeta;
import com.ragpos.inventory_service.application.port.out.StockCountStore.SubmitOutcome;
import com.ragpos.inventory_service.application.port.out.TenantApproverDirectory;
import com.ragpos.inventory_service.application.port.out.TenantApproverDirectory.ApproverAvailability;
import com.ragpos.inventory_service.domain.model.DiscrepancyReason;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SubmitCountResultTest {

	private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");
	private static final UUID STAFF = UUID.fromString("00000000-0000-0000-0000-000000000101");
	private static final UUID OTHER_STAFF = UUID.fromString("00000000-0000-0000-0000-000000000102");
	private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000100");
	private static final UUID PROD = UUID.fromString("00000000-0000-0000-0000-000000000201");
	private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000301");

	@Test
	void rejectsInvalidActualQuantityInPreviewWithoutRevealingSystemStock() {
		StockCountStore store = mock(StockCountStore.class);
		TenantApproverDirectory approvers = mock(TenantApproverDirectory.class);
		ReturnIncidentLinkPort incidents = mock(ReturnIncidentLinkPort.class);
		SubmitCountResult useCase = new SubmitCountResult(store, approvers, incidents);

		when(store.findSessionProductMeta(TENANT, SESSION)).thenReturn(Optional.of(
				new SessionProductMeta(SESSION, PROD, STAFF, "chai", 0, new BigDecimal("100.000"), "OPEN")));

		InventoryException negEx = assertThrows(InventoryException.class,
				() -> useCase.previewDelta(TENANT, STAFF, Set.of("inventory.count"), SESSION, new BigDecimal("-1")));
		assertEquals(400, negEx.status().value());
		assertFalse(negEx.getMessage().contains("100"));

		InventoryException scaleEx = assertThrows(InventoryException.class,
				() -> useCase.previewDelta(TENANT, STAFF, Set.of("inventory.count"), SESSION, new BigDecimal("1.25")));
		assertEquals("INVALID_QUANTITY_SCALE", scaleEx.code());
		assertFalse(scaleEx.getMessage().contains("100"));

		verify(store, never()).previewCount(any(), any(), any(), any());
		verify(store, never()).submitCount(any());

		// Cross-actor preview blocked 403
		assertEquals(403, assertThrows(InventoryException.class,
				() -> useCase.previewDelta(TENANT, OTHER_STAFF, Set.of("inventory.count"), SESSION, new BigDecimal("95")))
				.status().value());

		// Valid integer count -> calls previewCount and returns S and delta
		when(store.previewCount(TENANT, STAFF, SESSION, new BigDecimal("95")))
				.thenReturn(new PreviewOutcome.Ready(new CountPreviewResult(
						new BigDecimal("100.000"), new BigDecimal("95"), new BigDecimal("-5.000"), true)));
		CountPreviewResult preview = useCase.previewDelta(TENANT, STAFF, Set.of("inventory.count"), SESSION, new BigDecimal("95"));
		assertEquals(new BigDecimal("-5.000"), preview.deltaQuantity());
		assertTrue(preview.reasonRequired());
	}

	@Test
	void completesZeroDeltaRecountAndAttachesSourceIncidentLink() {
		StockCountStore store = mock(StockCountStore.class);
		TenantApproverDirectory approvers = mock(TenantApproverDirectory.class);
		ReturnIncidentLinkPort incidents = mock(ReturnIncidentLinkPort.class);
		SubmitCountResult useCase = new SubmitCountResult(store, approvers, incidents);

		UUID oldAdj = UUID.randomUUID();
		UUID oldCount = UUID.randomUUID();
		UUID incId = UUID.randomUUID();
		UUID countId = UUID.randomUUID();
		when(store.findSessionProductMeta(TENANT, SESSION)).thenReturn(Optional.of(
				new SessionProductMeta(SESSION, PROD, STAFF, "chai", 0, new BigDecimal("100.000"), "OPEN")));

		CountSubmissionResult stored = new CountSubmissionResult(
				countId, SESSION, PROD, "COMPLETED",
				new BigDecimal("100.000"), new BigDecimal("100"), BigDecimal.ZERO,
				null, null, null, null, null, oldCount, oldAdj, incId, Instant.now(), true);
		when(store.submitCount(any())).thenReturn(new SubmitOutcome.Submitted(stored));

		CountSubmissionResult res = useCase.submit(new SubmitCountResult.SubmitCommand(
				TENANT, STAFF, false, Set.of("inventory.count"), SESSION, "sub-0",
				new BigDecimal("100"), null, null));

		assertEquals("COMPLETED", res.sessionStatus());
		assertNull(res.adjustmentId());
		assertEquals(oldAdj, res.recountOfAdjustmentId());
		verify(incidents).attachCompletedCount(TENANT, incId, countId);
		verifyNoInteractions(approvers);
	}

	@Test
	void savesCountWithoutPendingRequestForSoleOwnerAndWhenApproverUnavailable() {
		StockCountStore store = mock(StockCountStore.class);
		TenantApproverDirectory approvers = mock(TenantApproverDirectory.class);
		ReturnIncidentLinkPort incidents = mock(ReturnIncidentLinkPort.class);
		SubmitCountResult useCase = new SubmitCountResult(store, approvers, incidents);

		when(store.findSessionProductMeta(TENANT, SESSION)).thenReturn(Optional.of(
				new SessionProductMeta(SESSION, PROD, OWNER, "chai", 0, new BigDecimal("100.000"), "OPEN")));
		when(approvers.checkOtherOwnerApprover(TENANT, OWNER))
				.thenReturn(new ApproverAvailability.NoneFound())
				.thenReturn(new ApproverAvailability.Unavailable("APPROVER_VERIFICATION_UNAVAILABLE", "Chưa có endpoint Auth"));

		UUID c1 = UUID.randomUUID();
		when(store.submitCount(argThat(cmd -> cmd != null && !cmd.createAdjustmentIfMismatch()
				&& "NO_OTHER_OWNER_APPROVER".equals(cmd.approvalBlockedReason()))))
				.thenReturn(new SubmitOutcome.Submitted(new CountSubmissionResult(
						c1, SESSION, PROD, "COMPLETED",
						new BigDecimal("100.000"), new BigDecimal("95"), new BigDecimal("-5.000"),
						"UNKNOWN", null, null, null, "NO_OTHER_OWNER_APPROVER",
						null, null, null, Instant.now(), true)));

		CountSubmissionResult soleOwnerRes = useCase.submit(new SubmitCountResult.SubmitCommand(
				TENANT, OWNER, true, Set.of("inventory.count"), SESSION, "sub-sole",
				new BigDecimal("95"), DiscrepancyReason.UNKNOWN, null));
		assertEquals("NO_OTHER_OWNER_APPROVER", soleOwnerRes.approvalBlockedReason());
		assertNull(soleOwnerRes.adjustmentId());

		// Unavailable Auth endpoint -> still saves valid count without self-approval or losing count
		UUID c2 = UUID.randomUUID();
		when(store.submitCount(argThat(cmd -> cmd != null && !cmd.createAdjustmentIfMismatch()
				&& "APPROVER_VERIFICATION_UNAVAILABLE".equals(cmd.approvalBlockedReason()))))
				.thenReturn(new SubmitOutcome.Submitted(new CountSubmissionResult(
						c2, SESSION, PROD, "COMPLETED",
						new BigDecimal("100.000"), new BigDecimal("95"), new BigDecimal("-5.000"),
						"DAMAGED", null, null, null, "APPROVER_VERIFICATION_UNAVAILABLE",
						null, null, null, Instant.now(), true)));

		CountSubmissionResult unavailRes = useCase.submit(new SubmitCountResult.SubmitCommand(
				TENANT, OWNER, true, Set.of("inventory.count"), SESSION, "sub-unavail",
				new BigDecimal("95"), DiscrepancyReason.DAMAGED, null));
		assertEquals("APPROVER_VERIFICATION_UNAVAILABLE", unavailRes.approvalBlockedReason());
		assertNull(unavailRes.adjustmentId());
	}

	@Test
	void createsPendingAdjustmentForStaffAndCommitsExpiredOnLateSubmit() {
		StockCountStore store = mock(StockCountStore.class);
		TenantApproverDirectory approvers = mock(TenantApproverDirectory.class);
		ReturnIncidentLinkPort incidents = mock(ReturnIncidentLinkPort.class);
		SubmitCountResult useCase = new SubmitCountResult(store, approvers, incidents);

		when(store.findSessionProductMeta(TENANT, SESSION)).thenReturn(Optional.of(
				new SessionProductMeta(SESSION, PROD, STAFF, "chai", 0, new BigDecimal("100.000"), "OPEN")));

		// Missing reason or blank OTHER description -> 400
		assertEquals("REASON_CODE_REQUIRED", assertThrows(InventoryException.class,
				() -> useCase.submit(new SubmitCountResult.SubmitCommand(
						TENANT, STAFF, false, Set.of("inventory.count"), SESSION, "sub-noreason",
						new BigDecimal("95"), null, null))).code());
		assertEquals(400, assertThrows(InventoryException.class,
				() -> useCase.submit(new SubmitCountResult.SubmitCommand(
						TENANT, STAFF, false, Set.of("inventory.count"), SESSION, "sub-other",
						new BigDecimal("95"), DiscrepancyReason.OTHER, "   "))).status().value());

		UUID adjId = UUID.randomUUID();
		UUID countId = UUID.randomUUID();
		CountSubmissionResult created = new CountSubmissionResult(
				countId, SESSION, PROD, "COMPLETED",
				new BigDecimal("100.000"), new BigDecimal("95"), new BigDecimal("-5.000"),
				"DAMAGED", "Vỡ 5 chai", adjId, "PENDING", null,
				null, null, null, Instant.now(), true);
		when(store.submitCount(argThat(cmd -> cmd != null && cmd.createAdjustmentIfMismatch())))
				.thenReturn(new SubmitOutcome.Submitted(created));

		CountSubmissionResult res = useCase.submit(new SubmitCountResult.SubmitCommand(
				TENANT, STAFF, false, Set.of("inventory.count"), SESSION, "sub-staff",
				new BigDecimal("95"), DiscrepancyReason.DAMAGED, "Vỡ 5 chai"));
		assertEquals(adjId, res.adjustmentId());
		assertEquals("PENDING", res.adjustmentStatus());

		// Late submit -> store commits EXPIRED and service throws 409 SESSION_EXPIRED
		Instant opened = Instant.parse("2026-12-13T09:00:00Z");
		when(store.submitCount(any())).thenReturn(new SubmitOutcome.Expired(
				new CountSessionView(SESSION, PROD, "EXPIRED", opened, opened.plusSeconds(900), 0, 2, null, null, null, false)));
		InventoryException expEx = assertThrows(InventoryException.class,
				() -> useCase.submit(new SubmitCountResult.SubmitCommand(
						TENANT, STAFF, false, Set.of("inventory.count"), SESSION, "sub-late",
						new BigDecimal("95"), DiscrepancyReason.DAMAGED, null)));
		assertEquals(409, expEx.status().value());
		assertEquals("SESSION_EXPIRED", expEx.code());
	}

	@Test
	void d903RecoversMissedIncidentAttachmentOnReplayAndSkipsCancelOrExpiry() {
		StockCountStore store = mock(StockCountStore.class);
		TenantApproverDirectory approvers = mock(TenantApproverDirectory.class);
		ReturnIncidentLinkPort incidents = mock(ReturnIncidentLinkPort.class);
		SubmitCountResult useCase = new SubmitCountResult(store, approvers, incidents);

		UUID incId = UUID.randomUUID();
		UUID countId = UUID.randomUUID();
		when(store.findSessionProductMeta(TENANT, SESSION)).thenReturn(Optional.of(
				new SessionProductMeta(SESSION, PROD, STAFF, "chai", 0, new BigDecimal("100.000"), "OPEN")));

		CountSubmissionResult firstCommit = new CountSubmissionResult(
				countId, SESSION, PROD, "COMPLETED",
				new BigDecimal("100.000"), new BigDecimal("100"), BigDecimal.ZERO,
				null, null, null, null, null, null, null, incId, Instant.now(), true);
		CountSubmissionResult replayCommit = new CountSubmissionResult(
				countId, SESSION, PROD, "COMPLETED",
				new BigDecimal("100.000"), new BigDecimal("100"), BigDecimal.ZERO,
				null, null, null, null, null, null, null, incId, Instant.now(), false);
		when(store.submitCount(any()))
				.thenReturn(new SubmitOutcome.Submitted(firstCommit))
				.thenReturn(new SubmitOutcome.Submitted(replayCommit));

		// First attempt commits count but incident attach throws transient error
		doThrow(InventoryException.serviceUnavailable("INCIDENT_TEMP_ERROR", "Lỗi tạm"))
				.doNothing()
				.when(incidents).attachCompletedCount(TENANT, incId, countId);

		SubmitCountResult.SubmitCommand cmd = new SubmitCountResult.SubmitCommand(
				TENANT, STAFF, false, Set.of("inventory.count"), SESSION, "sub-t14-recover",
				new BigDecimal("100"), null, null);
		assertEquals("INCIDENT_TEMP_ERROR", assertThrows(InventoryException.class, () -> useCase.submit(cmd)).code());

		// Retry with SAME requestKey receives newlySubmitted=false from store, yet MUST still recover incident link
		CountSubmissionResult recovered = useCase.submit(cmd);
		assertFalse(recovered.newlySubmitted());
		assertEquals(countId, recovered.countId());
		verify(incidents, times(2)).attachCompletedCount(TENANT, incId, countId);
		verify(store, times(2)).submitCount(any());
	}
}
