package com.ragpos.product_service.adapter.in.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ragpos.product_service.adapter.out.client.AuthProfileClient;
import com.ragpos.product_service.application.command.CreateProduct;
import com.ragpos.product_service.application.command.RetryInitialStock;
import com.ragpos.product_service.application.command.RetryInitialStock.InitialStockStatusView;
import com.ragpos.product_service.application.command.UpdateProduct;
import com.ragpos.product_service.application.port.out.OperationLookupStore;
import com.ragpos.product_service.application.port.out.OperationLookupStore.OperationStatusView;
import com.ragpos.product_service.application.port.out.ProductStore.ProductExportRow;
import com.ragpos.product_service.application.port.out.ProductStore.ProductView;
import com.ragpos.product_service.application.query.QueryProducts;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ProductControllerTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID userId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();

	private final AuthProfileClient auth = mock(AuthProfileClient.class);
	private final CreateProduct createProduct = mock(CreateProduct.class);
	private final UpdateProduct updateProduct = mock(UpdateProduct.class);
	private final QueryProducts queryProducts = mock(QueryProducts.class);
	private final RetryInitialStock retryInitialStock = mock(RetryInitialStock.class);
	private final OperationLookupStore operationLookupStore = mock(OperationLookupStore.class);

	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ProductController(
					auth, createProduct, updateProduct, queryProducts, retryInitialStock, operationLookupStore))
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();

	@Test
	void enforcesAuthAndExportPermissionsAndKeepsStaticRoutesWorking() throws Exception {
		when(auth.authenticate(null, null)).thenThrow(ProductException.unauthorized("UNAUTHORIZED", "Thiếu phiên."));
		mvc.perform(get("/api/products")).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.rejectionClass").value("AUTH_OR_PERMISSION"));

		// Export requires BOTH product.read and product.export
		authenticate("MANAGER", "product.read");
		mvc.perform(get("/api/products/export").header("Authorization", "Bearer tok"))
				.andExpect(status().isForbidden());

		authenticate("OWNER", "product.read", "product.export");
		when(queryProducts.export(tenantId, null, null, null)).thenReturn(List.of(
				new ProductExportRow("SP000001", "0012", "Nước suối", null, "chai",
						new BigDecimal("10000"), "VND", ProductStatus.ACTIVE)));
		mvc.perform(get("/api/products/export").header("Authorization", "Bearer tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].sku").value("SP000001"))
				.andExpect(jsonPath("$[0].barcode").value("0012"));
	}

	@Test
	void createsProductAndDistinguishesUpdateNullVsMissingFields() throws Exception {
		authenticate("OWNER", "product.manage", "inventory.stock_in");
		ProductView created = new ProductView(
				productId, tenantId, null, null, "SP000001", "0012", "Nước suối", "chai", 0,
				new BigDecimal("10000"), "VND", ProductStatus.ACTIVE, 0L, Instant.EPOCH,
				userId, Instant.EPOCH, Instant.EPOCH,
				InitialStockIntentType.ZERO_BALANCE_INIT, InitialStockStatus.SUCCEEDED, BigDecimal.ZERO, null, null);
		when(createProduct.execute(any())).thenReturn(created);

		mvc.perform(post("/api/products")
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-create")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"productName\":\"Nước suối\",\"unitCode\":\"chai\",\"sellingPrice\":10000}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.productId").value(productId.toString()))
				.andExpect(jsonPath("$.sku").value("SP000001"));

		// PUT with explicit barcode: null and omitted categoryId
		when(updateProduct.update(any())).thenReturn(created);
		mvc.perform(put("/api/products/{id}", productId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-upd")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"expectedVersion\":0,\"productName\":\"Nước suối mới\",\"sellingPrice\":12000,\"barcode\":null}"))
				.andExpect(status().isOk());

		ArgumentCaptor<UpdateProduct.UpdateCommand> captor = ArgumentCaptor.forClass(UpdateProduct.UpdateCommand.class);
		verify(updateProduct).update(captor.capture());
		org.junit.jupiter.api.Assertions.assertTrue(captor.getValue().updateBarcode());
		org.junit.jupiter.api.Assertions.assertNull(captor.getValue().barcode());
		org.junit.jupiter.api.Assertions.assertFalse(captor.getValue().updateCategory());
	}

	@Test
	void supportsOperationLookupAndRetryInitialStockWithDynamicPermissions() throws Exception {
		authenticate("WAREHOUSE_STAFF", "inventory.stock_in");
		when(operationLookupStore.findByKey(
				eq(tenantId), eq("RETRY_INITIAL_STOCK"), eq("k-retry"), eq(userId), eq(false), eq(Set.of("inventory.stock_in"))))
				.thenReturn(Optional.of(new OperationStatusView(
						"RETRY_INITIAL_STOCK", "k-retry", "SUCCEEDED", productId, "SP000001",
						"SUCCEEDED", null, null, null, Instant.EPOCH)));

		mvc.perform(get("/api/products/operations/RETRY_INITIAL_STOCK/k-retry")
						.header("Authorization", "Bearer tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("SUCCEEDED"))
				.andExpect(jsonPath("$.initialStockStatus").value("SUCCEEDED"));

		when(retryInitialStock.retryForProduct(tenantId, userId, Set.of("inventory.stock_in"), productId, "k-retry-2"))
				.thenReturn(new InitialStockStatusView(
						productId, InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.SUCCEEDED,
						new BigDecimal("5"), UUID.randomUUID(), null));

		mvc.perform(post("/api/products/{id}/initial-stock/retry", productId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-retry-2"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("SUCCEEDED"));

		// D3-06: Missing operation returns HTTP 200 with status NOT_FOUND and NO definitive rejection
		when(operationLookupStore.findByKey(
				eq(tenantId), eq("CREATE_PRODUCT"), eq("k-missing"), eq(userId), eq(false), eq(Set.of("inventory.stock_in"))))
				.thenReturn(Optional.empty());
		mvc.perform(get("/api/products/operations/CREATE_PRODUCT/k-missing")
						.header("Authorization", "Bearer tok"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("NOT_FOUND"))
				.andExpect(jsonPath("$.rejectionClass").doesNotExist());
	}

	@Test
	void enforcesD302MandatoryIdempotencyKeyAndD307StrictJsonFieldValidation() throws Exception {
		authenticate("OWNER", "product.manage", "inventory.stock_in");

		// D3-02: Retry requires valid Idempotency-Key
		when(retryInitialStock.retryForProduct(tenantId, userId, Set.of("product.manage", "inventory.stock_in"), productId, null))
				.thenThrow(ProductException.badRequest("MISSING_IDEMPOTENCY_KEY", "Thiếu khóa."));
		mvc.perform(post("/api/products/{id}/initial-stock/retry", productId)
						.header("Authorization", "Bearer tok"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("MISSING_IDEMPOTENCY_KEY"));

		// D3-07: Reject fractional, string, negative, overflow expectedVersion on PUT, discontinue, reactivate
		for (String badVersion : List.of("1.5", "\"0\"", "true", "-1", "99999999999999999999999")) {
			mvc.perform(put("/api/products/{id}", productId)
							.header("Authorization", "Bearer tok")
							.header("Idempotency-Key", "k-bad-ver")
							.contentType(MediaType.APPLICATION_JSON)
							.content("{\"expectedVersion\":" + badVersion + ",\"productName\":\"Sữa\",\"sellingPrice\":10000}"))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("INVALID_VERSION"))
					.andExpect(jsonPath("$.fieldErrors.expectedVersion").exists());

			mvc.perform(post("/api/products/{id}/discontinue", productId)
							.header("Authorization", "Bearer tok")
							.header("Idempotency-Key", "k-bad-disc")
							.contentType(MediaType.APPLICATION_JSON)
							.content("{\"expectedVersion\":" + badVersion + "}"))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("INVALID_VERSION"));

			mvc.perform(post("/api/products/{id}/reactivate", productId)
							.header("Authorization", "Bearer tok")
							.header("Idempotency-Key", "k-bad-react")
							.contentType(MediaType.APPLICATION_JSON)
							.content("{\"expectedVersion\":" + badVersion + "}"))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("INVALID_VERSION"));
		}

		// D3-07: Reject non-string productName/barcode/categoryId and non-numeric sellingPrice
		mvc.perform(put("/api/products/{id}", productId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-bad-name")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"expectedVersion\":0,\"productName\":{\"a\":1},\"sellingPrice\":10000}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.fieldErrors.productName").exists());

		mvc.perform(put("/api/products/{id}", productId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-bad-bc")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"expectedVersion\":0,\"productName\":\"Sữa\",\"barcode\":[\"0012\"],\"sellingPrice\":10000}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.fieldErrors.barcode").exists());

		mvc.perform(put("/api/products/{id}", productId)
						.header("Authorization", "Bearer tok")
						.header("Idempotency-Key", "k-bad-price")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"expectedVersion\":0,\"productName\":\"Sữa\",\"sellingPrice\":true}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.fieldErrors.sellingPrice").exists());
	}

	private void authenticate(String role, String... permissions) {
		when(auth.authenticate("Bearer tok", null))
				.thenReturn(new AuthProfileClient.Profile(userId, tenantId, role, Set.of(permissions), false, false));
	}
}
