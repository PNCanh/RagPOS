package com.ragpos.inventory_service.adapter.in.web;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ragpos.inventory_service.adapter.out.client.AuthProfileClient;
import com.ragpos.inventory_service.application.command.InitializeProductBalance;
import com.ragpos.inventory_service.application.command.IssueOrderStock;
import com.ragpos.inventory_service.application.command.ReconcileReservations;
import com.ragpos.inventory_service.application.command.ReleaseOrderReservation;
import com.ragpos.inventory_service.application.command.ReserveOrderStock;
import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore.InternalOrderOperationView;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore.OperationStatusView;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ActiveReservationLine;
import com.ragpos.inventory_service.application.port.out.ReservationStore.IssueResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.OrderReservationLookupView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ProductReservationsView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.RecheckResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReconciliationItemView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReconciliationQueuePage;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReleaseResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationHistoryItem;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationHistoryPage;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationItemView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationResult;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore;
import com.ragpos.inventory_service.application.query.QueryReservations;
import com.ragpos.inventory_service.application.query.QueryStockLedger;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.PriceVerificationStatus;
import com.ragpos.inventory_service.domain.model.ReservationStatus;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ReservationControllersTest {

	private static final Instant NOW = Instant.parse("2026-12-16T09:00:00Z");

	private final UUID tenantId = UUID.randomUUID();
	private final UUID ownerId = UUID.randomUUID();
	private final UUID staffId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();
	private final UUID orderId = UUID.randomUUID();
	private final UUID orderItemId = UUID.randomUUID();
	private final UUID resId = UUID.randomUUID();
	private final UUID recId = UUID.randomUUID();

	private final AuthProfileClient auth = mock(AuthProfileClient.class);
	private final ReservationStore reservationStore = mock(ReservationStore.class);
	private final ProductCatalogClient productCatalog = mock(ProductCatalogClient.class);
	private final ReserveOrderStock reserveOrderStock = mock(ReserveOrderStock.class);
	private final ReleaseOrderReservation releaseOrderReservation = mock(ReleaseOrderReservation.class);
	private final IssueOrderStock issueOrderStock = mock(IssueOrderStock.class);
	private final ReconcileReservations reconcileReservations = mock(ReconcileReservations.class);
	private final OperationLookupStore operationLookup = mock(OperationLookupStore.class);

	private final QueryReservations queryReservations = new QueryReservations(
			reservationStore, productCatalog, Clock.fixed(NOW, ZoneOffset.UTC));

	private final InternalServiceAuthInterceptor internalAuthInterceptor = buildInternalInterceptor();

	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
					new ReservationController(auth, queryReservations, reconcileReservations),
					new StockLedgerController(auth, mock(QueryStockLedger.class), operationLookup))
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();

	private final MockMvc internalMvc = MockMvcBuilders.standaloneSetup(
					new InternalInventoryController(
							mock(InitializeProductBalance.class),
							operationLookup,
							mock(StockCountQueryStore.class),
							mock(BalanceStore.class)),
					new InternalSalesInventoryController(
							reserveOrderStock,
							releaseOrderReservation,
							issueOrderStock,
							reconcileReservations,
							queryReservations))
			.addInterceptors(internalAuthInterceptor)
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();

	private static InternalServiceAuthInterceptor buildInternalInterceptor() {
		InternalAuthProperties props = new InternalAuthProperties();
		props.setCredentials(Map.of(
				"product-service", "prod-secret",
				"order-service", "order-secret",
				"payment-service", "pay-secret"));
		return new InternalServiceAuthInterceptor(new CredentialMapServiceCallerVerifier(props));
	}

	@Test
	void enforcesInternalCallerMatrixAndRestrictedOrderOperationLookups() throws Exception {
		when(reserveOrderStock.execute(any())).thenReturn(new ReservationResult(
				resId, orderId, ReservationStatus.ACTIVE, PriceVerificationStatus.VERIFIED,
				NOW.plusSeconds(600),
				List.of(new ReservationItemView(UUID.randomUUID(), orderItemId, productId, new BigDecimal("2")))));
		when(releaseOrderReservation.execute(any())).thenReturn(
				new ReleaseResult(resId, ReservationStatus.RELEASED, NOW));
		when(issueOrderStock.execute(any())).thenReturn(
				new IssueResult(UUID.randomUUID(), resId, NOW, Map.of(orderItemId, UUID.randomUUID())));
		when(reconcileReservations.recordLatePaymentAfterRelease(any())).thenReturn(UUID.randomUUID());
		UUID stock = UUID.randomUUID(), sale = UUID.randomUUID();
		when(reservationStore.findByOrderId(tenantId, orderId)).thenReturn(Optional.of(
				new OrderReservationLookupView(
						resId, orderId, ReservationStatus.COMMITTED, PriceVerificationStatus.VERIFIED,
						false, NOW.plusSeconds(600), NOW, null, null, null, List.of(), stock,
						List.of(new com.ragpos.inventory_service.application.port.out.ReservationStore.SaleTransaction(
								stock, orderItemId, productId, sale)))));
		when(operationLookup.findInternalOrderOp(any(), any(), any())).thenAnswer(inv -> {
			String opType = inv.getArgument(1, String.class);
			String key = inv.getArgument(2, String.class);
			if (!Set.of("RESERVE_ORDER", "RELEASE_RESERVATION", "ISSUE_ORDER").contains(opType)) {
				throw InventoryException.forbidden("FORBIDDEN", "Not allowed");
			}
			return new InternalOrderOperationView(
					opType, key, "SUCCEEDED", resId, resId, orderId, tenantId, null, null, null, NOW);
		});

		// product-service blocked on reservations, reserve lookup & late-payment-alert -> 403
		internalMvc.perform(post("/internal/inventory/reservations")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "prod-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isForbidden());
		internalMvc.perform(get("/internal/inventory/operations/RESERVE_ORDER/op-1?tenantId=" + tenantId)
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "prod-secret"))
				.andExpect(status().isForbidden());
		internalMvc.perform(post("/internal/inventory/reservations/" + resId + "/late-payment-alert")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "prod-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isForbidden());

		// order-service blocked on INITIAL_STOCK and STOCK_IN lookups -> 403
		internalMvc.perform(get("/internal/inventory/operations/INITIAL_STOCK/init-1?tenantId=" + tenantId)
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret"))
				.andExpect(status().isForbidden());
		internalMvc.perform(get("/internal/inventory/operations/STOCK_IN/sin-1?tenantId=" + tenantId)
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret"))
				.andExpect(status().isForbidden());

		// order-service allowed on all 3 reservation operation lookups, reserve, release, issue, by-order, late-payment-alert
		for (String op : List.of("RESERVE_ORDER", "RELEASE_RESERVATION", "ISSUE_ORDER")) {
			internalMvc.perform(get("/internal/inventory/operations/" + op + "/k-" + op + "?tenantId=" + tenantId)
							.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret"))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.operationType").value(op))
					.andExpect(jsonPath("$.status").value("SUCCEEDED"));
		}

		internalMvc.perform(post("/internal/inventory/reservations")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"tenantId\":\"" + tenantId + "\",\"orderId\":\"" + orderId + "\",\"operationId\":\"" + UUID.randomUUID() + "\",\"items\":[]}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.priceVerificationStatus").value("VERIFIED"));

		internalMvc.perform(post("/internal/inventory/reservations/" + resId + "/release")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"tenantId\":\"" + tenantId + "\",\"orderId\":\"" + orderId + "\",\"requestKey\":\"rel-1\",\"paymentClosedVerified\":true,\"reasonCode\":\"CANNOT_PAY\",\"reasonDetail\":\"Hủy\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("RELEASED"));

		internalMvc.perform(post("/internal/inventory/reservations/" + resId + "/issue")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"tenantId\":\"" + tenantId + "\",\"orderId\":\"" + orderId + "\",\"operationId\":\"" + UUID.randomUUID() + "\",\"paymentId\":\"" + UUID.randomUUID() + "\",\"paidAt\":\"" + NOW + "\",\"items\":[{\"orderItemId\":\"" + orderItemId + "\",\"productId\":\"" + productId + "\",\"quantity\":2}]}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.lineTransactions[0].saleTransactionId").isNotEmpty());

		internalMvc.perform(get("/internal/inventory/reservations/by-order/" + orderId + "?tenantId=" + tenantId)
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.reservationId").value(resId.toString()))
				.andExpect(jsonPath("$.status").value("COMMITTED"))
				.andExpect(jsonPath("$.stockOperationId").value(stock.toString()))
				.andExpect(jsonPath("$.lineTransactions[0].orderItemId").value(orderItemId.toString()))
				.andExpect(jsonPath("$.lineTransactions[0].productId").value(productId.toString()))
				.andExpect(jsonPath("$.lineTransactions[0].saleTransactionId").value(sale.toString()));

		String lookup = "/internal/inventory/reservations/by-order/" + orderId + "?tenantId=" + tenantId;
		internalMvc.perform(get(lookup).header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret")
				.header("X-Tenant-Id", UUID.randomUUID())).andExpect(status().isForbidden());
		internalMvc.perform(get(lookup).header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret")
				.header("X-Source-Service", "payment-service")).andExpect(status().isForbidden());

		// payment-service allowed ONLY on late-payment-alert -> 202
		internalMvc.perform(post("/internal/inventory/reservations/" + resId + "/late-payment-alert")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "pay-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"tenantId\":\"" + tenantId + "\",\"orderId\":\"" + orderId + "\",\"paymentId\":\"" + UUID.randomUUID() + "\",\"paidAt\":\"" + NOW + "\",\"note\":\"QR settled late\"}"))
				.andExpect(status().isAccepted())
				.andExpect(jsonPath("$.alertId").isNotEmpty());

		internalMvc.perform(post("/internal/inventory/reservations")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "pay-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isForbidden());
	}

	@Test
	void enforcesPublicR18PrivacyRbacAndWritesJacksonContractFixture() throws Exception {
		when(auth.authenticate("Bearer staff-tok", null)).thenReturn(new AuthProfileClient.Profile(
				staffId, tenantId, "WAREHOUSE_STAFF",
				Set.of("inventory.read", "inventory.history.read"), false, false));
		when(auth.authenticate("Bearer owner-tok", null)).thenReturn(new AuthProfileClient.Profile(
				ownerId, tenantId, "OWNER",
				Set.of("inventory.read", "inventory.history.read"), false, false));

		ProductReservationsView activeView = new ProductReservationsView(
				productId,
				new BigDecimal("5.000"),
				NOW,
				List.of(new ActiveReservationLine(
						resId, orderId, new BigDecimal("5.000"),
						NOW.minusSeconds(300), NOW.plusSeconds(300),
						ReservationStatus.ACTIVE, PriceVerificationStatus.VERIFIED, false)));
		when(reservationStore.findActiveProductReservations(tenantId, productId, NOW)).thenReturn(activeView);

		ReservationHistoryPage historyPage = new ReservationHistoryPage(
				List.of(new ReservationHistoryItem(
						UUID.randomUUID(), resId, orderId, productId, "SP000001", "Trà xanh C2",
						"chai", 0, "RESERVE", new BigDecimal("5.000"),
						BigDecimal.ZERO, new BigDecimal("5.000"), null, "order-service",
						"Giữ hàng đơn bán", NOW)),
				0, 20, 1, 1);
		when(reservationStore.findReservationHistory(tenantId, null, null, null, null, null, 0, 20))
				.thenReturn(historyPage);
		when(productCatalog.findByIds(tenantId, List.of(productId))).thenReturn(Map.of(
				productId, new ProductSummary(productId, "SP000001", "893001", "Trà xanh C2", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE", 1L)));

		ReconciliationQueuePage reconPage = new ReconciliationQueuePage(
				List.of(new ReconciliationItemView(
						resId, orderId, ReservationStatus.ACTIVE, PriceVerificationStatus.VERIFIED,
						true, NOW.minusSeconds(360), NOW.minusSeconds(30), NOW.plusSeconds(270),
						3, NOW.minusSeconds(50), "UNKNOWN", "Order/Payment chưa phản hồi", NOW.minusSeconds(30), true)),
				0, 20, 1, 1);
		when(reservationStore.findReconciliations(tenantId, 0, 20)).thenReturn(reconPage);

		RecheckResult recheckResult = new RecheckResult(
				recId, resId, orderId, ReservationStatus.EXPIRED, false, "CLOSED_UNPAID",
				"Đã xác nhận khóa thu tiền và nhả giữ chỗ.", NOW);
		when(reconcileReservations.manualRecheck(tenantId, ownerId, resId, "recheck-k1")).thenReturn(recheckResult);

		OperationStatusView recheckLookup = new OperationStatusView(
				"RECHECK_RESERVATION", "recheck-k1", "SUCCEEDED", recId, null, null, null, null, NOW);
		when(operationLookup.findPublicByKey(
				tenantId, "RECHECK_RESERVATION", "recheck-k1", ownerId, true, Set.of("inventory.read", "inventory.history.read")))
				.thenReturn(Optional.of(recheckLookup));

		// WAREHOUSE_STAFF with inventory.read gets R detail without customer/phone/amount/payment!
		String rDetailJson = mvc.perform(get("/api/inventory/balances/" + productId + "/reservations")
						.header("Authorization", "Bearer staff-tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.reservedTotal").value(5.0))
				.andExpect(jsonPath("$.lines[0].orderId").value(orderId.toString()))
				.andReturn().getResponse().getContentAsString();
		String lower = rDetailJson.toLowerCase();
		assertFalse(lower.contains("customer"));
		assertFalse(lower.contains("phone"));
		assertFalse(lower.contains("amount"));
		assertFalse(lower.contains("payment"));

		// WAREHOUSE_STAFF gets reservation history cleanly
		String historyJson = mvc.perform(get("/api/inventory/ledger/reservations")
						.header("Authorization", "Bearer staff-tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].sku").value("SP000001"))
				.andReturn().getResponse().getContentAsString();

		// WAREHOUSE_STAFF FORBIDDEN from OWNER reconciliations & RECHECK_RESERVATION
		mvc.perform(get("/api/inventory/reconciliations")
						.header("Authorization", "Bearer staff-tok"))
				.andExpect(status().isForbidden());
		mvc.perform(post("/api/inventory/reconciliations/" + resId + "/recheck")
						.header("Authorization", "Bearer staff-tok")
						.header("Idempotency-Key", "recheck-k-staff"))
				.andExpect(status().isForbidden());

		// OWNER allowed on reconciliations, recheck, and RECHECK_RESERVATION lookup
		String reconJson = mvc.perform(get("/api/inventory/reconciliations")
						.header("Authorization", "Bearer owner-tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].requiresReconciliation").value(true))
				.andExpect(jsonPath("$.items[0].canManualRecheck").value(true))
				.andReturn().getResponse().getContentAsString();

		String recheckJson = mvc.perform(post("/api/inventory/reconciliations/" + resId + "/recheck")
						.header("Authorization", "Bearer owner-tok")
						.header("Idempotency-Key", "recheck-k1"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.outcome").value("CLOSED_UNPAID"))
				.andReturn().getResponse().getContentAsString();

		String lookupJson = mvc.perform(get("/api/inventory/operations/RECHECK_RESERVATION/recheck-k1")
						.header("Authorization", "Bearer owner-tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.resourceId").value(recId.toString()))
				.andReturn().getResponse().getContentAsString();

		// Write real Spring MVC Jackson fixture for FE contract tests
		JsonMapper mapper = JsonMapper.builder().build();
		Map<String, JsonNode> fixture = new LinkedHashMap<>();
		fixture.put("productReservations", mapper.readTree(rDetailJson));
		fixture.put("reservationHistory", mapper.readTree(historyJson));
		fixture.put("reconciliationQueue", mapper.readTree(reconJson));
		fixture.put("recheckResult", mapper.readTree(recheckJson));
		fixture.put("recheckLookup", mapper.readTree(lookupJson));

		Path fixturePath = Path.of("..", "..", "web", "tests", "fixtures", "reservation-contract.json")
				.toAbsolutePath().normalize();
		Files.createDirectories(fixturePath.getParent());
		Files.writeString(fixturePath, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(fixture));
	}

	@Test
	void d12_08And02_serializesPriceChangedLineErrorsSeparatesMalformedJsonAndPropagatesRecheck409() throws Exception {
		when(auth.authenticate("Bearer owner-tok", null)).thenReturn(new AuthProfileClient.Profile(
				ownerId, tenantId, "OWNER",
				Set.of("inventory.read", "inventory.history.read"), false, false));

		// D12-08: PRICE_CHANGED_BEFORE_RESERVE preserves code + currentSellingPrice + other lineErrors
		when(reserveOrderStock.execute(any())).thenThrow(InventoryException.conflictLines(
				"PRICE_CHANGED_BEFORE_RESERVE",
				"Giá bán sản phẩm vừa thay đổi trước khi giữ hàng.",
				List.of(
						new InventoryException.LineError(
								0, productId, "PRICE_CHANGED_BEFORE_RESERVE",
								"Giá vừa thay đổi.", null, orderItemId, new BigDecimal("2"),
								new BigDecimal("12500"), "ACTIVE"),
						new InventoryException.LineError(
								1, UUID.randomUUID(), "INSUFFICIENT_AVAILABLE",
								"Không đủ hàng khả dụng.", BigDecimal.ONE, UUID.randomUUID(),
								new BigDecimal("5"), null, null))));

		internalMvc.perform(post("/internal/inventory/reservations")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"tenantId\":\"" + tenantId + "\",\"orderId\":\"" + orderId + "\",\"operationId\":\"" + UUID.randomUUID() + "\",\"items\":[]}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("PRICE_CHANGED_BEFORE_RESERVE"))
				.andExpect(jsonPath("$.lineErrors[0].code").value("PRICE_CHANGED_BEFORE_RESERVE"))
				.andExpect(jsonPath("$.lineErrors[0].currentSellingPrice").value(12500))
				.andExpect(jsonPath("$.lineErrors[1].code").value("INSUFFICIENT_AVAILABLE"));

		org.mockito.Mockito.doThrow(InventoryException.conflictLines("RESERVATION_REJECTED", "Đang kiểm kê",
				List.of(new InventoryException.LineError(0, productId, "PRODUCT_COUNT_IN_PROGRESS",
						"Đang kiểm kê", null, orderItemId, BigDecimal.ONE, null, null))))
				.when(reserveOrderStock).execute(any());
		internalMvc.perform(post("/internal/inventory/reservations")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"tenantId\":\"" + tenantId + "\",\"orderId\":\"" + orderId + "\",\"operationId\":\"" + UUID.randomUUID() + "\",\"items\":[]}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RESERVATION_REJECTED"))
				.andExpect(jsonPath("$.lineErrors[0].productId").value(productId.toString()));

		// D12-08: Malformed JSON / invalid body -> 400 INVALID_REQUEST
		internalMvc.perform(post("/internal/inventory/reservations")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "order-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{not-json"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		// D12-02: Pre-expiry manual recheck returns 409 RESERVATION_NOT_EXPIRED
		when(reconcileReservations.manualRecheck(tenantId, ownerId, resId, "recheck-early"))
				.thenThrow(InventoryException.conflict("RESERVATION_NOT_EXPIRED", "Chưa hết hạn 10 phút."));
		mvc.perform(post("/api/inventory/reconciliations/" + resId + "/recheck")
						.header("Authorization", "Bearer owner-tok")
						.header("Idempotency-Key", "recheck-early"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("RESERVATION_NOT_EXPIRED"));
	}
}
