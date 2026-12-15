package com.ragpos.inventory_service.adapter.in.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ragpos.inventory_service.InventoryController;
import com.ragpos.inventory_service.adapter.out.client.AuthProfileClient;
import com.ragpos.inventory_service.application.command.CompensateStockTransaction;
import com.ragpos.inventory_service.application.command.CreateStockInVoucher;
import com.ragpos.inventory_service.application.command.CreateStockOutVoucher;
import com.ragpos.inventory_service.application.command.ManageThreshold;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore;
import com.ragpos.inventory_service.application.port.out.VoucherStore.VoucherResult;
import com.ragpos.inventory_service.application.query.QueryInventoryBalances;
import com.ragpos.inventory_service.application.query.QueryOwnerAlerts;
import com.ragpos.inventory_service.application.query.QueryOwnerAlerts.PollAlertsResponse;
import com.ragpos.inventory_service.application.query.QueryStockLedger;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryException.LineError;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class InventoryCoreControllersTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID userId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();

	private final AuthProfileClient auth = mock(AuthProfileClient.class);
	private final QueryInventoryBalances queryBalances = mock(QueryInventoryBalances.class);
	private final CreateStockInVoucher createStockIn = mock(CreateStockInVoucher.class);
	private final CreateStockOutVoucher createStockOut = mock(CreateStockOutVoucher.class);
	private final CompensateStockTransaction compensate = mock(CompensateStockTransaction.class);
	private final ManageThreshold manageThreshold = mock(ManageThreshold.class);
	private final QueryOwnerAlerts queryAlerts = mock(QueryOwnerAlerts.class);
	private final QueryStockLedger queryLedger = mock(QueryStockLedger.class);
	private final OperationLookupStore operationLookup = mock(OperationLookupStore.class);

	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
					new InventoryController(),
					new InventoryBalanceController(auth, queryBalances),
					new StockVoucherController(auth, createStockIn, createStockOut, compensate, manageThreshold),
					new InventoryAlertController(auth, queryAlerts),
					new StockLedgerController(auth, queryLedger, operationLookup))
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();

	@Test
	void preservesBothStatusEndpointsAndEnforcesAuthPermissionsAndOwnerOnlyRoutes() throws Exception {
		mvc.perform(get("/status")).andExpect(status().isOk()).andExpect(jsonPath("$.service").value("inventory-service"));
		mvc.perform(get("/api/inventory/status")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));

		// Missing auth -> 401
		when(auth.authenticate(null, null)).thenThrow(InventoryException.unauthorized("UNAUTHORIZED", "Thiếu phiên."));
		mvc.perform(get("/api/inventory/balances")).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.rejectionClass").value("AUTH_OR_PERMISSION"));

		// Warehouse staff blocked from Owner-only alerts, compensate, threshold
		authenticate("WAREHOUSE_STAFF", "inventory.read", "inventory.stock_in", "inventory.stock_out");
		mvc.perform(get("/api/inventory/alerts").header("Authorization", "Bearer tok"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("OWNER_ONLY"));

		mvc.perform(post("/api/inventory/transactions/{id}/compensate", UUID.randomUUID())
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-comp")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"quantity\":2}"))
				.andExpect(status().isForbidden());

		mvc.perform(put("/api/inventory/balances/{id}/threshold", productId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-thr")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"minimumQuantity\":5}"))
				.andExpect(status().isForbidden());

		// Owner alert polling succeeds with unacknowledgedOnly & pagination
		authenticate("OWNER", "inventory.read", "inventory.threshold.manage");
		when(queryAlerts.listForOwner(tenantId, Boolean.TRUE, null, 0, 50))
				.thenReturn(new PollAlertsResponse(List.of(), 0L, Instant.EPOCH));
		mvc.perform(get("/api/inventory/alerts").param("unacknowledgedOnly", "true").header("Authorization", "Bearer tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.unacknowledgedCount").value(0));

		// D4-10: Missing minimumQuantity ({}) -> 400 VALIDATION_ERROR; {"minimumQuantity": null} -> valid clear
		mvc.perform(put("/api/inventory/balances/{id}/threshold", productId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-thr-empty")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
				.andExpect(jsonPath("$.fieldErrors.minimumQuantity").exists());

		when(manageThreshold.update(tenantId, userId, true, productId, "k-thr-null", null))
				.thenReturn(new QueryInventoryBalances.InventoryBalanceView(
						productId, "SP1", null, "Nước", "chai", 0, "ACTIVE", true,
						BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN, null,
						com.ragpos.inventory_service.domain.model.StockStatus.NORMAL, false, 2L, Instant.EPOCH, false));
		mvc.perform(put("/api/inventory/balances/{id}/threshold", productId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-thr-null")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"minimumQuantity\":null}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.productId").value(productId.toString()))
				.andExpect(jsonPath("$.minimumQuantity").doesNotExist());
	}

	@Test
	void returnsLineErrorsOnVoucherFailureAndHttp200NotFoundOnMissingPublicOperation() throws Exception {
		authenticate("WAREHOUSE_STAFF", "inventory.stock_out");

		when(createStockOut.execute(any())).thenThrow(InventoryException.conflictLines(
				"VOUCHER_VALIDATION_FAILED", "Không đủ khả dụng.",
				List.of(new LineError(0, productId, "INSUFFICIENT_AVAILABLE_STOCK", "Thiếu hàng", new BigDecimal("4")))));

		mvc.perform(post("/api/inventory/vouchers/stock-out")
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-out-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"reasonCode\":\"DAMAGED\",\"lines\":[{\"productId\":\"" + productId + "\",\"quantity\":5}]}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.rejectionClass").value("DEFINITIVE_BUSINESS_REJECTION"))
				.andExpect(jsonPath("$.lineErrors[0].code").value("INSUFFICIENT_AVAILABLE_STOCK"))
				.andExpect(jsonPath("$.lineErrors[0].availableQuantity").value(4));

		// D3-06: Missing public operation returns HTTP 200 with status NOT_FOUND
		when(operationLookup.findPublicByKey(eq(tenantId), eq("STOCK_OUT"), eq("k-missing"), eq(userId), eq(false), any()))
				.thenReturn(Optional.empty());
		mvc.perform(get("/api/inventory/operations/STOCK_OUT/k-missing")
						.header("Authorization", "Bearer tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("NOT_FOUND"))
				.andExpect(jsonPath("$.rejectionClass").doesNotExist());

		// Replay returns 200 OK instead of 201 Created
		authenticate("OWNER", "inventory.stock_in");
		when(createStockIn.execute(any())).thenReturn(new VoucherResult(
				UUID.randomUUID(), "PK-IN-000001", "STOCK_IN", "NEW_PURCHASE",
				null, null, null, userId, Instant.EPOCH, null, List.of(), true));
		mvc.perform(post("/api/inventory/vouchers/stock-in")
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-in-replay")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"reasonCode\":\"NEW_PURCHASE\",\"lines\":[{\"productId\":\"" + productId + "\",\"quantity\":5}]}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.replayed").value(true));
	}

	private void authenticate(String role, String... permissions) {
		when(auth.authenticate("Bearer tok", null))
				.thenReturn(new AuthProfileClient.Profile(userId, tenantId, role, Set.of(permissions), false, false));
	}
}
