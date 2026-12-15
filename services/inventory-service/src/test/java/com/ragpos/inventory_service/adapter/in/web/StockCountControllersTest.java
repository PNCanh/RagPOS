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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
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

	@Test
	void d1008MatchesAndVerifiesExactStockCountContractJsonFixture() throws Exception {
		JsonMapper mapper = JsonMapper.builder().build();

		UUID fxTenant = UUID.fromString("11111111-1111-4111-8111-111111111001");
		UUID fxOwner = UUID.fromString("11111111-1111-4111-8111-111111111002");
		UUID fxStaff = UUID.fromString("11111111-1111-4111-8111-111111111003");
		UUID fxProd = UUID.fromString("11111111-1111-4111-8111-111111111004");
		UUID fxLegacyProd = UUID.fromString("11111111-1111-4111-8111-111111111005");
		UUID fxSession = UUID.fromString("11111111-1111-4111-8111-111111111006");
		UUID fxLegacySession = UUID.fromString("11111111-1111-4111-8111-111111111007");
		UUID fxCount = UUID.fromString("11111111-1111-4111-8111-111111111008");
		UUID fxZeroCount = UUID.fromString("11111111-1111-4111-8111-111111111009");
		UUID fxLegacyCount = UUID.fromString("11111111-1111-4111-8111-111111111010");
		UUID fxAdj = UUID.fromString("11111111-1111-4111-8111-111111111011");
		UUID fxLegacyAdj = UUID.fromString("11111111-1111-4111-8111-111111111012");
		UUID fxTx = UUID.fromString("11111111-1111-4111-8111-111111111013");
		Instant fxNow = Instant.parse("2026-12-15T10:00:00Z");

		AuthProfileClient fxAuth = mock(AuthProfileClient.class);
		OpenCountSession fxOpen = mock(OpenCountSession.class);
		ManageCountSession fxManage = mock(ManageCountSession.class);
		SubmitCountResult fxSubmit = mock(SubmitCountResult.class);
		ProcessAdjustmentRequest fxProcess = mock(ProcessAdjustmentRequest.class);
		StockCountStore fxCountStore = mock(StockCountStore.class);
		StockCountQueryStore fxQueryStore = mock(StockCountQueryStore.class);
		ProductCatalogClient fxCatalog = mock(ProductCatalogClient.class);
		OperationLookupStore fxOpLookup = mock(OperationLookupStore.class);

		QueryStockCounts fxQueries = new QueryStockCounts(
				fxCountStore, fxQueryStore, fxCatalog, Clock.fixed(fxNow, ZoneOffset.UTC));

		MockMvc contractMvc = MockMvcBuilders.standaloneSetup(
						new StockCountController(fxAuth, fxOpen, fxManage, fxSubmit, fxQueries),
						new StockAdjustmentController(fxAuth, fxProcess, fxQueries),
						new StockLedgerController(fxAuth, mock(QueryStockLedger.class), fxOpLookup))
				.setControllerAdvice(new GlobalExceptionHandler())
				.build();

		when(fxAuth.authenticate("Bearer owner-fx", null)).thenReturn(new AuthProfileClient.Profile(
				fxOwner, fxTenant, "OWNER",
				Set.of("inventory.count", "inventory.history.read", "inventory.adjust.approve"),
				false, false));

		CountSessionView fxOpenView = new CountSessionView(
				fxSession, fxProd, "OPEN", fxNow, fxNow.plusSeconds(900),
				0, 2, null, null, null, false);
		CountSessionView fxExtendedView = new CountSessionView(
				fxSession, fxProd, "OPEN", fxNow, fxNow.plusSeconds(1500),
				1, 2, null, null, null, false);
		CountSessionView fxCancelledView = new CountSessionView(
				fxSession, fxProd, "CANCELLED", fxNow, fxNow.plusSeconds(1500),
				1, 2, null, null, null, false);

		when(fxOpen.open(fxTenant, fxOwner,
				Set.of("inventory.count", "inventory.history.read", "inventory.adjust.approve"),
				fxProd, "k-open", null, null)).thenReturn(fxOpenView);
		when(fxCountStore.findActiveSessionForActor(fxTenant, fxOwner))
				.thenReturn(Optional.of(fxOpenView))
				.thenReturn(Optional.empty());
		when(fxManage.extend(eq(fxTenant), eq(fxOwner), any(), eq(fxSession), eq("k-ext")))
				.thenReturn(fxExtendedView);
		when(fxManage.cancel(eq(fxTenant), eq(fxOwner), eq(true), any(), eq(fxSession), eq("Hủy ca kiểm kê"), eq("k-can")))
				.thenReturn(fxCancelledView);
		when(fxSubmit.previewDelta(eq(fxTenant), eq(fxOwner), any(), eq(fxSession), eq(new BigDecimal("8"))))
				.thenReturn(new CountPreviewResult(new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("-2"), true));
		when(fxSubmit.submit(any()))
				.thenReturn(new CountSubmissionResult(
						fxCount, fxSession, fxProd, "COMPLETED",
						new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("-2"),
						DiscrepancyReason.DAMAGED.name(), "Vỡ chai", fxAdj, "PENDING", null,
						null, null, null, fxNow, true))
				.thenReturn(new CountSubmissionResult(
						fxZeroCount, fxSession, fxProd, "COMPLETED",
						new BigDecimal("10"), new BigDecimal("10"), BigDecimal.ZERO,
						null, null, null, null, null,
						null, null, null, fxNow, true));

		CountSessionRow openBlindRow = new CountSessionRow(
				fxSession, fxProd, "OPEN", fxNow, fxNow.plusSeconds(900),
				0, 2, fxStaff, null, null, null, null, null, null,
				null, new BigDecimal("10"), null, null, null, null, null, null, null);
		CountSessionRow completedLegacyRow = new CountSessionRow(
				fxLegacySession, fxLegacyProd, "COMPLETED", fxNow.minusSeconds(3600), fxNow.minusSeconds(2700),
				0, 2, fxStaff, null, null, null, fxNow.minusSeconds(3300), null, null,
				fxLegacyCount, new BigDecimal("5"), new BigDecimal("4"), new BigDecimal("-1"),
				DiscrepancyReason.LOST.name(), "Thiếu 1", fxNow.minusSeconds(3300), fxAdj, "PENDING");
		when(fxQueryStore.searchSessions(any()))
				.thenReturn(new PagedSessionsResult(List.of(openBlindRow, completedLegacyRow), 0, 20, 2L, 1));
		when(fxQueryStore.findSessionById(fxTenant, fxLegacySession))
				.thenReturn(Optional.of(completedLegacyRow));

		AdjustmentRow activeAdjRow = new AdjustmentRow(
				fxAdj, fxCount, fxSession, fxProd, "PENDING", fxStaff,
				null, null, null, null, null, null, fxNow.minusSeconds(72 * 3600L + 60),
				new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("-2"),
				DiscrepancyReason.DAMAGED.name(), "Vỡ chai", fxNow.minusSeconds(72 * 3600L + 60),
				null, null, null, new BigDecimal("9"), new BigDecimal("1"));
		AdjustmentRow legacyAdjRow = new AdjustmentRow(
				fxLegacyAdj, fxLegacyCount, fxLegacySession, fxLegacyProd, "REJECTED", fxStaff,
				fxOwner, "Số liệu chưa khớp", null, null, fxNow.minusSeconds(600), null, fxNow.minusSeconds(1200),
				new BigDecimal("5"), new BigDecimal("4"), new BigDecimal("-1"),
				DiscrepancyReason.LOST.name(), "Thiếu 1", fxNow.minusSeconds(1200),
				null, null, null, null, null);
		when(fxQueryStore.searchAdjustments(any()))
				.thenReturn(new PagedAdjustmentsResult(List.of(activeAdjRow, legacyAdjRow), 0, 20, 2L, 1));
		when(fxQueryStore.findAdjustmentById(fxTenant, fxAdj))
				.thenReturn(Optional.of(activeAdjRow));
		when(fxCatalog.findByIds(eq(fxTenant), any()))
				.thenReturn(Map.of(fxProd, new ProductSummary(
						fxProd, "SP0001", "8930001", "Sữa tươi", "chai", 0, new BigDecimal("15000"), "VND", "ACTIVE")));
		when(fxCatalog.getById(fxTenant, fxProd))
				.thenReturn(Optional.of(new ProductSummary(
						fxProd, "SP0001", "8930001", "Sữa tươi", "chai", 0, new BigDecimal("15000"), "VND", "ACTIVE")));
		when(fxCatalog.getById(fxTenant, fxLegacyProd))
				.thenReturn(Optional.empty());

		when(fxProcess.approve(eq(fxTenant), eq(fxOwner), eq(true), any(), eq(fxAdj), eq("k-app")))
				.thenReturn(new AdjustmentDecisionResult(
						fxAdj, fxCount, fxProd, "APPROVED", new BigDecimal("-2"),
						fxTx, new BigDecimal("9"), new BigDecimal("7"), new BigDecimal("1"),
						null, null, fxNow, null, false));
		when(fxProcess.reject(eq(fxTenant), eq(fxOwner), eq(true), any(), eq(fxAdj), eq("Số liệu chưa khớp"), eq("k-rej")))
				.thenReturn(new AdjustmentDecisionResult(
						fxAdj, fxCount, fxProd, "REJECTED", new BigDecimal("-2"),
						null, null, null, null,
						"Số liệu chưa khớp", null, fxNow, null, false));
		when(fxProcess.withdraw(eq(fxTenant), eq(fxOwner), any(), eq(fxAdj), eq("Đếm lại nhầm lô"), eq("k-wd")))
				.thenReturn(new AdjustmentDecisionResult(
						fxAdj, fxCount, fxProd, "WITHDRAWN", new BigDecimal("-2"),
						null, null, null, null,
						null, "Đếm lại nhầm lô", null, fxNow, false));
		when(fxOpLookup.findPublicByKey(eq(fxTenant), eq("SUBMIT_COUNT"), eq("k-sub-1"), eq(fxOwner), eq(true), any()))
				.thenReturn(Optional.of(new OperationStatusView(
						"SUBMIT_COUNT", "k-sub-1", "SUCCEEDED", fxCount, null, null, null, null, fxNow)));

		Map<String, Object> ids = new LinkedHashMap<>();
		ids.put("tenantId", fxTenant.toString());
		ids.put("ownerId", fxOwner.toString());
		ids.put("staffId", fxStaff.toString());
		ids.put("productId", fxProd.toString());
		ids.put("legacyProductId", fxLegacyProd.toString());
		ids.put("sessionId", fxSession.toString());
		ids.put("legacySessionId", fxLegacySession.toString());
		ids.put("countId", fxCount.toString());
		ids.put("zeroCountId", fxZeroCount.toString());
		ids.put("legacyCountId", fxLegacyCount.toString());
		ids.put("adjustmentId", fxAdj.toString());
		ids.put("legacyAdjustmentId", fxLegacyAdj.toString());
		ids.put("txId", fxTx.toString());

		Map<String, JsonNode> responses = new LinkedHashMap<>();
		responses.put("openSession", mapper.readTree(contractMvc.perform(post("/api/inventory/counts/sessions")
						.header("Authorization", "Bearer owner-fx")
						.header("Idempotency-Key", "k-open")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"productId\":\"" + fxProd + "\"}"))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("activeSession", mapper.readTree(contractMvc.perform(get("/api/inventory/counts/sessions/active")
						.header("Authorization", "Bearer owner-fx"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("activeSessionEmpty", mapper.readTree(contractMvc.perform(get("/api/inventory/counts/sessions/active")
						.header("Authorization", "Bearer owner-fx"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("extendSession", mapper.readTree(contractMvc.perform(post("/api/inventory/counts/sessions/{id}/extend", fxSession)
						.header("Authorization", "Bearer owner-fx")
						.header("Idempotency-Key", "k-ext"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("cancelSession", mapper.readTree(contractMvc.perform(post("/api/inventory/counts/sessions/{id}/cancel", fxSession)
						.header("Authorization", "Bearer owner-fx")
						.header("Idempotency-Key", "k-can")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"reason\":\"Hủy ca kiểm kê\"}"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("previewCount", mapper.readTree(contractMvc.perform(post("/api/inventory/counts/sessions/{id}/preview", fxSession)
						.header("Authorization", "Bearer owner-fx")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"actualQuantity\":8}"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("submitWithDelta", mapper.readTree(contractMvc.perform(post("/api/inventory/counts/sessions/{id}/submit", fxSession)
						.header("Authorization", "Bearer owner-fx")
						.header("Idempotency-Key", "k-sub-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"actualQuantity\":8,\"reasonCode\":\"DAMAGED\",\"note\":\"Vỡ chai\"}"))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("submitZeroDelta", mapper.readTree(contractMvc.perform(post("/api/inventory/counts/sessions/{id}/submit", fxSession)
						.header("Authorization", "Bearer owner-fx")
						.header("Idempotency-Key", "k-sub-0")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"actualQuantity\":10}"))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("listSessions", mapper.readTree(contractMvc.perform(get("/api/inventory/counts/sessions")
						.header("Authorization", "Bearer owner-fx"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("sessionDetail", mapper.readTree(contractMvc.perform(get("/api/inventory/counts/sessions/{id}", fxLegacySession)
						.header("Authorization", "Bearer owner-fx"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("listAdjustments", mapper.readTree(contractMvc.perform(get("/api/inventory/adjustments")
						.header("Authorization", "Bearer owner-fx"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("adjustmentDetail", mapper.readTree(contractMvc.perform(get("/api/inventory/adjustments/{id}", fxAdj)
						.header("Authorization", "Bearer owner-fx"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("approveAdjustment", mapper.readTree(contractMvc.perform(post("/api/inventory/adjustments/{id}/approve", fxAdj)
						.header("Authorization", "Bearer owner-fx")
						.header("Idempotency-Key", "k-app"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("rejectAdjustment", mapper.readTree(contractMvc.perform(post("/api/inventory/adjustments/{id}/reject", fxAdj)
						.header("Authorization", "Bearer owner-fx")
						.header("Idempotency-Key", "k-rej")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"decisionReason\":\"Số liệu chưa khớp\"}"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("withdrawAdjustment", mapper.readTree(contractMvc.perform(post("/api/inventory/adjustments/{id}/withdraw", fxAdj)
						.header("Authorization", "Bearer owner-fx")
						.header("Idempotency-Key", "k-wd")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"withdrawReason\":\"Đếm lại nhầm lô\"}"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
		responses.put("operationLookup", mapper.readTree(contractMvc.perform(get("/api/inventory/operations/SUBMIT_COUNT/k-sub-1")
						.header("Authorization", "Bearer owner-fx"))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));

		when(fxSubmit.submit(any()))
				.thenThrow(InventoryException.conflict("SESSION_EXPIRED", "Phiên kiểm kê đã hết hạn."));
		when(fxProcess.approve(eq(fxTenant), eq(fxOwner), eq(true), any(), eq(fxAdj), eq("k-app-low")))
				.thenThrow(InventoryException.conflict("ADJUSTMENT_BELOW_RESERVED", "Không thể duyệt vì S' nhỏ hơn đặt trước R."));

		Map<String, Object> errors = new LinkedHashMap<>();
		for (var entry : Map.of(
				"sessionExpired", Map.entry(409, contractMvc.perform(post("/api/inventory/counts/sessions/{id}/submit", fxSession)
								.header("Authorization", "Bearer owner-fx")
								.header("Idempotency-Key", "k-sub-exp")
								.contentType(MediaType.APPLICATION_JSON)
								.content("{\"actualQuantity\":8,\"reasonCode\":\"DAMAGED\"}"))
						.andExpect(status().isConflict()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)),
				"adjustmentBelowReserved", Map.entry(409, contractMvc.perform(post("/api/inventory/adjustments/{id}/approve", fxAdj)
								.header("Authorization", "Bearer owner-fx")
								.header("Idempotency-Key", "k-app-low"))
						.andExpect(status().isConflict()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)),
				"invalidReasonCode", Map.entry(400, contractMvc.perform(post("/api/inventory/counts/sessions/{id}/submit", fxSession)
								.header("Authorization", "Bearer owner-fx")
								.header("Idempotency-Key", "k-sub-bad")
								.contentType(MediaType.APPLICATION_JSON)
								.content("{\"actualQuantity\":8,\"reasonCode\":\"BREAKAGE\"}"))
						.andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)))
				.entrySet()) {
			var errBody = (tools.jackson.databind.node.ObjectNode) mapper.readTree(entry.getValue().getValue());
			org.junit.jupiter.api.Assertions.assertTrue(errBody.hasNonNull("timestamp"));
			errBody.put("timestamp", fxNow.toString());
			errors.put(entry.getKey(), Map.of("status", entry.getValue().getKey(), "body", errBody));
		}

		Map<String, Object> fullContract = new LinkedHashMap<>();
		fullContract.put("ids", ids);
		fullContract.put("responses", responses);
		fullContract.put("errors", errors);

		Path fixturePath = Files.exists(Path.of("pom.xml"))
				? Path.of("..", "..", "web", "tests", "fixtures", "stock-count-contract.json")
				: Path.of("web", "tests", "fixtures", "stock-count-contract.json");
		JsonNode actualTree = mapper.valueToTree(fullContract);
		if (!Files.exists(fixturePath) || Boolean.getBoolean("updateStockCountContractFixture")) {
			Files.createDirectories(fixturePath.getParent());
			Files.writeString(
					fixturePath,
					mapper.writerWithDefaultPrettyPrinter().writeValueAsString(actualTree) + System.lineSeparator(),
					java.nio.charset.StandardCharsets.UTF_8);
		}
		JsonNode expectedTree = mapper.readTree(Files.readString(fixturePath, java.nio.charset.StandardCharsets.UTF_8));
		org.junit.jupiter.api.Assertions.assertEquals(expectedTree, actualTree,
				"BE StockCount/Adjustment JSON contract must match web/tests/fixtures/stock-count-contract.json");
	}
}
