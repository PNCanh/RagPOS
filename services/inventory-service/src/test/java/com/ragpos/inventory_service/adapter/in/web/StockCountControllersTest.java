package com.ragpos.inventory_service.adapter.in.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ragpos.inventory_service.adapter.out.client.AuthProfileClient;
import com.ragpos.inventory_service.application.command.InitializeProductBalance;
import com.ragpos.inventory_service.application.command.ManageCountSession;
import com.ragpos.inventory_service.application.command.OpenCountSession;
import com.ragpos.inventory_service.application.command.ProcessAdjustmentRequest;
import com.ragpos.inventory_service.application.command.SubmitCountResult;
import com.ragpos.inventory_service.application.port.out.AdjustmentStore.AdjustmentDecisionResult;
import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore.OperationStatusView;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore.AdjustmentRow;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore.CountSessionRow;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore.PagedAdjustmentsResult;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore.PagedSessionsResult;
import com.ragpos.inventory_service.application.port.out.StockCountStore;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountPreviewResult;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSessionView;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSubmissionResult;
import com.ragpos.inventory_service.application.query.QueryStockCounts;
import com.ragpos.inventory_service.application.query.QueryStockLedger;
import com.ragpos.inventory_service.domain.model.DiscrepancyReason;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class StockCountControllersTest {

	private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");

	private final UUID tenantId = UUID.randomUUID();
	private final UUID ownerId = UUID.randomUUID();
	private final UUID staffAnId = UUID.randomUUID();
	private final UUID staffBinhId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();
	private final UUID sessionId = UUID.randomUUID();
	private final UUID adjId = UUID.randomUUID();

	private final AuthProfileClient auth = mock(AuthProfileClient.class);
	private final OpenCountSession openSession = mock(OpenCountSession.class);
	private final ManageCountSession manageSession = mock(ManageCountSession.class);
	private final SubmitCountResult submitCount = mock(SubmitCountResult.class);
	private final ProcessAdjustmentRequest processAdjustment = mock(ProcessAdjustmentRequest.class);
	private final StockCountStore stockCountStore = mock(StockCountStore.class);
	private final StockCountQueryStore stockCountQueryStore = mock(StockCountQueryStore.class);
	private final ProductCatalogClient productCatalog = mock(ProductCatalogClient.class);
	private final BalanceStore balanceStore = mock(BalanceStore.class);
	private final OperationLookupStore operationLookup = mock(OperationLookupStore.class);

	private final QueryStockCounts realQueryStockCounts = new QueryStockCounts(
			stockCountStore,
			stockCountQueryStore,
			productCatalog,
			Clock.fixed(NOW, ZoneOffset.UTC));

	private final InternalServiceAuthInterceptor internalAuthInterceptor = buildInternalInterceptor();

	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
					new StockCountController(auth, openSession, manageSession, submitCount, realQueryStockCounts),
					new StockAdjustmentController(auth, processAdjustment, realQueryStockCounts),
					new StockLedgerController(auth, mock(QueryStockLedger.class), operationLookup))
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();

	private final MockMvc internalMvc = MockMvcBuilders.standaloneSetup(
					new InternalInventoryController(
							mock(InitializeProductBalance.class),
							operationLookup,
							stockCountQueryStore,
							balanceStore))
			.addInterceptors(internalAuthInterceptor)
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();

	private static InternalServiceAuthInterceptor buildInternalInterceptor() {
		InternalAuthProperties props = new InternalAuthProperties();
		props.setCredentials(Map.of(
				"product-service", "prod-secret",
				"order-service", "order-secret"));
		return new InternalServiceAuthInterceptor(new CredentialMapServiceCallerVerifier(props));
	}

	@Test
	void supportsSessionLifecycleBlindHistoryAndRbacIsolation() throws Exception {
		authenticate("Bearer an-tok", staffAnId, "WAREHOUSE_STAFF", "inventory.count", "inventory.history.read");
		CountSessionView openView = new CountSessionView(
				sessionId, productId, "OPEN", NOW, NOW.plusSeconds(900),
				0, 2, null, null, null, false);
		when(openSession.open(tenantId, staffAnId, Set.of("inventory.count", "inventory.history.read"),
				productId, "k-open-1", null, null)).thenReturn(openView);

		mvc.perform(post("/api/inventory/counts/sessions")
						.header("Authorization", "Bearer an-tok")
						.header("Idempotency-Key", "k-open-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"productId\":\"" + productId + "\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.sessionId").value(sessionId.toString()))
				.andExpect(jsonPath("$.cutoffOnHand").doesNotExist());

		when(stockCountStore.findActiveSessionForActor(tenantId, staffAnId)).thenReturn(Optional.of(openView));
		mvc.perform(get("/api/inventory/counts/sessions/active").header("Authorization", "Bearer an-tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.activeSession.sessionId").value(sessionId.toString()));

		CountSessionView extended = new CountSessionView(
				sessionId, productId, "OPEN", NOW, NOW.plusSeconds(1500),
				1, 2, null, null, null, false);
		when(manageSession.extend(eq(tenantId), eq(staffAnId), any(), eq(sessionId), eq("k-ext-1")))
				.thenReturn(extended);
		mvc.perform(post("/api/inventory/counts/sessions/{id}/extend", sessionId)
						.header("Authorization", "Bearer an-tok")
						.header("Idempotency-Key", "k-ext-1"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.extensionCount").value(1));

		when(submitCount.previewDelta(eq(tenantId), eq(staffAnId), any(), eq(sessionId), eq(new BigDecimal("8"))))
				.thenReturn(new CountPreviewResult(new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("-2"), true));
		mvc.perform(post("/api/inventory/counts/sessions/{id}/preview", sessionId)
						.header("Authorization", "Bearer an-tok")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"actualQuantity\":8}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deltaQuantity").value(-2))
				.andExpect(jsonPath("$.reasonRequired").value(true));

		when(submitCount.submit(any()))
				.thenReturn(new CountSubmissionResult(
						UUID.randomUUID(), sessionId, productId, "COMPLETED",
						new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("-2"),
						"DAMAGED", "Vỡ chai", adjId, "PENDING", null,
						null, null, null, NOW, true));
		mvc.perform(post("/api/inventory/counts/sessions/{id}/submit", sessionId)
						.header("Authorization", "Bearer an-tok")
						.header("Idempotency-Key", "k-sub-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"actualQuantity\":8,\"reasonCode\":\"DAMAGED\",\"note\":\"Vỡ chai\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.adjustmentId").value(adjId.toString()))
				.andExpect(jsonPath("$.adjustmentStatus").value("PENDING"));

		// Blind count: querying OPEN session detail NEVER leaks system/actual/delta
		CountSessionRow openRow = new CountSessionRow(
				sessionId, productId, "OPEN", NOW, NOW.plusSeconds(900), 0, 2, staffAnId,
				null, null, null, null, null, null,
				null, new BigDecimal("10"), null, null, null, null, null, null, null);
		when(stockCountQueryStore.findSessionById(tenantId, sessionId)).thenReturn(Optional.of(openRow));
		when(productCatalog.getById(tenantId, productId)).thenReturn(Optional.of(
				new ProductSummary(productId, "SP001", "111", "Sữa", "chai", 0, BigDecimal.TEN, "VND", "ACTIVE")));

		mvc.perform(get("/api/inventory/counts/sessions/{id}", sessionId).header("Authorization", "Bearer an-tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("OPEN"))
				.andExpect(jsonPath("$.systemQuantity").doesNotExist())
				.andExpect(jsonPath("$.actualQuantity").doesNotExist())
				.andExpect(jsonPath("$.deltaQuantity").doesNotExist())
				.andExpect(jsonPath("$.cutoffOnHand").doesNotExist());

		// Cross-actor isolation (SC17): Staff Binh CANNOT view Staff An's session or adjustment
		authenticate("Bearer binh-tok", staffBinhId, "WAREHOUSE_STAFF", "inventory.count", "inventory.history.read");
		mvc.perform(get("/api/inventory/counts/sessions/{id}", sessionId).header("Authorization", "Bearer binh-tok"))
				.andExpect(status().isForbidden());

		AdjustmentRow anAdj = new AdjustmentRow(
				adjId, UUID.randomUUID(), sessionId, productId, "PENDING", staffAnId,
				null, null, null, null, null, null, NOW.minusSeconds(73 * 3600L),
				new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("-2"),
				DiscrepancyReason.DAMAGED.name(), "Vỡ chai", NOW.minusSeconds(73 * 3600L),
				null, null, null, new BigDecimal("10"), BigDecimal.ZERO);
		when(stockCountQueryStore.findAdjustmentById(tenantId, adjId)).thenReturn(Optional.of(anAdj));
		mvc.perform(get("/api/inventory/adjustments/{id}", adjId).header("Authorization", "Bearer binh-tok"))
				.andExpect(status().isForbidden());

		// List scoping passes countedBy/requestedBy = staffBinhId for non-owner
		when(stockCountQueryStore.searchSessions(any()))
				.thenReturn(new PagedSessionsResult(List.of(), 0, 20, 0L, 0));
		mvc.perform(get("/api/inventory/counts/sessions").header("Authorization", "Bearer binh-tok"))
				.andExpect(status().isOk());
		verify(stockCountQueryStore).searchSessions(argFilterFor(tenantId, staffBinhId));

		when(stockCountQueryStore.searchAdjustments(any()))
				.thenReturn(new PagedAdjustmentsResult(List.of(), 0, 20, 0L, 0));
		mvc.perform(get("/api/inventory/adjustments").header("Authorization", "Bearer binh-tok"))
				.andExpect(status().isOk());
		verify(stockCountQueryStore).searchAdjustments(argAdjFilterFor(tenantId, staffBinhId));
	}

	@Test
	void enforcesAdjustmentPermissionsOverdueComputationAndCanonicalOperationLookups() throws Exception {
		// Staff cannot approve or reject adjustments even with inventory.count
		authenticate("Bearer staff-tok", staffAnId, "WAREHOUSE_STAFF", "inventory.count", "inventory.history.read");
		when(processAdjustment.approve(eq(tenantId), eq(staffAnId), eq(false), any(), eq(adjId), eq("k-app")))
				.thenThrow(InventoryException.forbidden("FORBIDDEN", "Chỉ Chủ hộ mới được duyệt."));
		mvc.perform(post("/api/inventory/adjustments/{id}/approve", adjId)
						.header("Authorization", "Bearer staff-tok")
						.header("Idempotency-Key", "k-app"))
				.andExpect(status().isForbidden());

		// Owner sees adjustment across tenant with strictly > 3 days overdue calculation (72h01m -> true)
		authenticate("Bearer owner-tok", ownerId, "OWNER",
				"inventory.count", "inventory.history.read", "inventory.adjust.approve");
		UUID incidentId = UUID.randomUUID();
		AdjustmentRow overdueAdj = new AdjustmentRow(
				adjId, UUID.randomUUID(), sessionId, productId, "PENDING", staffAnId,
				null, null, null, null, null, null, NOW.minusSeconds(72 * 3600L + 60),
				new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("-2"),
				DiscrepancyReason.DAMAGED.name(), "Hỏng", NOW.minusSeconds(72 * 3600L + 60),
				null, null, incidentId, new BigDecimal("9"), new BigDecimal("1"));
		when(stockCountQueryStore.findAdjustmentById(tenantId, adjId)).thenReturn(Optional.of(overdueAdj));
		when(productCatalog.getById(tenantId, productId)).thenReturn(Optional.of(
				new ProductSummary(productId, "SP001", "111", "Sữa", "chai", 0, BigDecimal.TEN, "VND", "ACTIVE")));

		mvc.perform(get("/api/inventory/adjustments/{id}", adjId).header("Authorization", "Bearer owner-tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.isOverdue").value(true))
				.andExpect(jsonPath("$.currentOnHand").value(9))
				.andExpect(jsonPath("$.currentReserved").value(1))
				.andExpect(jsonPath("$.projectedOnHand").value(7))
				.andExpect(jsonPath("$.sourceIncidentId").value(incidentId.toString()))
				.andExpect(jsonPath("$.canApprove").value(true));

		when(processAdjustment.approve(eq(tenantId), eq(ownerId), eq(true), any(), eq(adjId), eq("k-app-owner")))
				.thenReturn(new AdjustmentDecisionResult(
						adjId, overdueAdj.countId(), productId, "APPROVED", new BigDecimal("-2"),
						UUID.randomUUID(), new BigDecimal("9"), new BigDecimal("7"), new BigDecimal("1"),
						null, null, NOW, null, false));
		mvc.perform(post("/api/inventory/adjustments/{id}/approve", adjId)
						.header("Authorization", "Bearer owner-tok")
						.header("Idempotency-Key", "k-app-owner"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("APPROVED"))
				.andExpect(jsonPath("$.onHandAfter").value(7));

		// Canonical Phase 2 operation lookup rejects cross-actor/staff and accepts owner/actor (V2-05, V3-03)
		authenticate("Bearer binh-tok", staffBinhId, "WAREHOUSE_STAFF", "inventory.count");
		for (String op : List.of(
				"OPEN_COUNT_SESSION", "EXTEND_COUNT_SESSION", "CANCEL_COUNT_SESSION",
				"SUBMIT_COUNT", "WITHDRAW_ADJUSTMENT", "APPROVE_ADJUSTMENT", "REJECT_ADJUSTMENT")) {
			when(operationLookup.findPublicByKey(eq(tenantId), eq(op), eq("an-key"), eq(staffBinhId), eq(false), any()))
					.thenThrow(InventoryException.forbidden("FORBIDDEN", "Không có quyền."));
			mvc.perform(get("/api/inventory/operations/{op}/an-key", op)
							.header("Authorization", "Bearer binh-tok"))
					.andExpect(status().isForbidden());
		}

		when(operationLookup.findPublicByKey(eq(tenantId), eq("SUBMIT_COUNT"), eq("k-sub-1"), eq(ownerId), eq(true), any()))
				.thenReturn(Optional.of(new OperationStatusView(
						"SUBMIT_COUNT", "k-sub-1", "SUCCEEDED", overdueAdj.countId(), null, null, null, null, NOW)));
		mvc.perform(get("/api/inventory/operations/SUBMIT_COUNT/k-sub-1")
						.header("Authorization", "Bearer owner-tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("SUCCEEDED"));
	}

	@Test
	void restrictsInternalPosCountStatusEndpointToOrderServiceOnlyAndOmitsSensitiveFields() throws Exception {
		// product-service is blocked 403
		internalMvc.perform(post("/internal/inventory/products/count-status")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "prod-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"tenantId\":\"" + tenantId + "\",\"productIds\":[\"" + productId + "\"]}"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("INTERNAL_SERVICE_FORBIDDEN"));

		// order-service succeeds 200 without exposing sessionId, countedBy, cutoffOnHand, or deltaQuantity
		UUID otherProd = UUID.randomUUID();
		Instant expiresAt = NOW.plusSeconds(900);
		when(stockCountQueryStore.findActiveCountExpiries(eq(tenantId), any()))
				.thenReturn(Map.of(productId, expiresAt));
		when(balanceStore.findPendingNegativeAdjustmentProductIds(eq(tenantId), any()))
				.thenReturn(Set.of(otherProd));

		internalMvc.perform(post("/internal/inventory/products/count-status")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"tenantId\":\"" + tenantId + "\",\"productIds\":[\"" + productId + "\",\"" + otherProd + "\"]}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].productId").value(productId.toString()))
				.andExpect(jsonPath("$.items[0].isBeingCounted").value(true))
				.andExpect(jsonPath("$.items[0].countSessionExpiresAt").exists())
				.andExpect(jsonPath("$.items[0].hasPendingNegativeAdjustment").value(false))
				.andExpect(jsonPath("$.items[0].sessionId").doesNotExist())
				.andExpect(jsonPath("$.items[0].countedBy").doesNotExist())
				.andExpect(jsonPath("$.items[0].cutoffOnHand").doesNotExist())
				.andExpect(jsonPath("$.items[0].deltaQuantity").doesNotExist())
				.andExpect(jsonPath("$.items[1].productId").value(otherProd.toString()))
				.andExpect(jsonPath("$.items[1].isBeingCounted").value(false))
				.andExpect(jsonPath("$.items[1].hasPendingNegativeAdjustment").value(true));
	}

	private void authenticate(String header, UUID userId, String role, String... perms) {
		when(auth.authenticate(header, null))
				.thenReturn(new AuthProfileClient.Profile(userId, tenantId, role, Set.of(perms), false, false));
	}

	private static StockCountQueryStore.SessionFilter argFilterFor(UUID tenantId, UUID countedBy) {
		return org.mockito.ArgumentMatchers.argThat(f ->
				f != null && tenantId.equals(f.tenantId()) && countedBy.equals(f.countedBy()));
	}

	private static StockCountQueryStore.AdjustmentFilter argAdjFilterFor(UUID tenantId, UUID requestedBy) {
		return org.mockito.ArgumentMatchers.argThat(f ->
				f != null && tenantId.equals(f.tenantId()) && requestedBy.equals(f.requestedBy()));
	}
}
