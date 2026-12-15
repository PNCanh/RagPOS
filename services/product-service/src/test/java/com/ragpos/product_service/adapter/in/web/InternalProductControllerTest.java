package com.ragpos.product_service.adapter.in.web;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ragpos.product_service.application.port.out.ProductStore.CatalogPage;
import com.ragpos.product_service.application.port.out.ProductStore.ProductSnapshot;
import com.ragpos.product_service.application.query.QueryProducts;
import com.ragpos.product_service.domain.model.ProductStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class InternalProductControllerTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();
	private final QueryProducts queryProducts = mock(QueryProducts.class);
	private final InternalServiceAuthInterceptor interceptor = new InternalServiceAuthInterceptor(
			new CredentialMapServiceCallerVerifier(Map.of(
					"inventory-service", "inv-cred",
					"order-service", "ord-cred"
			)));

	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new InternalProductController(queryProducts))
			.addInterceptors(interceptor)
			.setControllerAdvice(new GlobalExceptionHandler())
			.build();

	@Test
	void servesSnapshotsAndBatchLookupToAuthorizedServicesAndEnforcesOrderActiveOnly() throws Exception {
		ProductSnapshot snap = new ProductSnapshot(
				productId, tenantId, "SP000001", "0012", "Nước suối", "chai", 0,
				new BigDecimal("10000"), "VND", ProductStatus.ACTIVE, 2L, Instant.parse("2026-12-14T10:00:00Z"));
		when(queryProducts.getInternalById(tenantId, productId)).thenReturn(snap);
		when(queryProducts.batchLookup(eq(tenantId), eq(List.of(productId)))).thenReturn(Map.of(productId, snap));
		when(queryProducts.internalLookup(tenantId, "suối", null, true, 50)).thenReturn(List.of(snap));
		when(queryProducts.internalCatalogPage(tenantId, null, false, null, 200))
				.thenReturn(new CatalogPage(List.of(snap), null, false));

		mvc.perform(get("/internal/products/{id}", productId)
						.param("tenantId", tenantId.toString())
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "inv-cred"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.sku").value("SP000001"))
				.andExpect(jsonPath("$.version").value(2))
				.andExpect(jsonPath("$.sellingPrice").value(10000));

		mvc.perform(post("/internal/products/batch-lookup")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "ord-cred")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"tenantId\":\"" + tenantId + "\",\"productIds\":[\"" + productId + "\"]}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$['" + productId + "'].unitCode").value("chai"));

		mvc.perform(get("/internal/products/lookup")
						.param("tenantId", tenantId.toString())
						.param("q", "suối")
						.param("activeOnly", "true")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "ord-cred"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].sku").value("SP000001"));
		verify(queryProducts).internalLookup(tenantId, "suối", null, true, 50);

		// Order service requesting activeOnly=false is blocked 403 by interceptor
		mvc.perform(get("/internal/products/lookup")
						.param("tenantId", tenantId.toString())
						.param("activeOnly", "false")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "ord-cred"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("INTERNAL_SERVICE_FORBIDDEN"));

		mvc.perform(get("/internal/products/catalog")
						.param("tenantId", tenantId.toString())
						.param("activeOnly", "false")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "inv-cred"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].productId").value(productId.toString()))
				.andExpect(jsonPath("$.items[0].tenantId").value(tenantId.toString()))
				.andExpect(jsonPath("$.hasMore").value(false));

		mvc.perform(get("/internal/products/catalog")
						.param("tenantId", tenantId.toString())
						.param("activeOnly", "false")
						.header(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "ord-cred"))
				.andExpect(status().isForbidden());
	}
}
