package com.ragpos.inventory_service.adapter.in.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.command.ManageReturnReceipts;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore.ReceiptItemView;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore.ReceiptView;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** User-JWT guard (ragpos-common filter + @RequirePermission) of the return-receipt endpoints. Runs on H2. */
@org.springframework.test.context.TestPropertySource(properties = "inventory.count.expiry-scheduler-enabled=false")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReturnReceiptAuthWebTest {

	private static final String JWT_SECRET = "test-only-jwt-secret-0123456789abcdef";

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private ManageReturnReceipts receipts;

	private final UUID tenantId = UUID.randomUUID();
	private final UUID userId = UUID.randomUUID();
	private final UUID returnId = UUID.randomUUID();
	private final UUID receiptId = UUID.randomUUID();

	private String token(String... permissions) {
		return Jwts.builder()
				.issuer("ragpos-auth")
				.subject("u")
				.issuedAt(Date.from(Instant.now()))
				.expiration(Date.from(Instant.now().plusSeconds(120)))
				.claim("user_id", userId.toString())
				.claim("tenant_id", tenantId.toString())
				.claim("role", "WAREHOUSE_STAFF")
				.claim("permissions", List.of(permissions))
				.claim("sid", UUID.randomUUID().toString())
				.signWith(Keys.hmacShaKeyFor(JWT_SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
				.compact();
	}

	private String body() {
		return """
				{"returnId":"%s","note":"n","lines":[{"returnItemId":"%s","sellableQuantity":1,"damagedQuantity":0}]}
				""".formatted(returnId, UUID.randomUUID());
	}

	private ReceiptView view() {
		return new ReceiptView(receiptId, returnId, UUID.randomUUID(), "CONFIRMED", userId,
				Instant.parse("2030-01-01T00:00:00Z"), "n", UUID.randomUUID(), Instant.parse("2030-01-01T00:00:00Z"),
				List.of(new ReceiptItemView(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
						UUID.randomUUID(), new BigDecimal("1"), new BigDecimal("1"), BigDecimal.ZERO, null, null, null)), "ORD-1");
	}

	@Test
	void withoutTokenIs401() throws Exception {
		mvc.perform(post("/api/inventory/return-receipts")
						.header("Idempotency-Key", "k")
						.contentType(MediaType.APPLICATION_JSON).content(body()))
				.andExpect(status().isUnauthorized());
		verify(receipts, never()).receive(any(), any(), any(), any());
	}

	@Test
	void withoutPermissionIs403() throws Exception {
		mvc.perform(post("/api/inventory/return-receipts")
						.header("Authorization", "Bearer " + token("inventory.stock_in"))
						.header("Idempotency-Key", "k")
						.contentType(MediaType.APPLICATION_JSON).content(body()))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.errorCode").value("PERMISSION_DENIED"));
		mvc.perform(get("/api/inventory/return-receipts/{id}", receiptId)
						.header("Authorization", "Bearer " + token("inventory.stock_in")))
				.andExpect(status().isForbidden());
		verify(receipts, never()).receive(any(), any(), any(), any());
	}

	@Test
	void permittedUserCreatesReadsAndLists() throws Exception {
		when(receipts.receive(eq(tenantId), eq(userId), eq("k1"), any())).thenReturn(view());
		when(receipts.get(tenantId, receiptId)).thenReturn(view());
		when(receipts.list(tenantId, returnId)).thenReturn(List.of(view()));
		String jwt = "Bearer " + token("inventory.return.receive");

		mvc.perform(post("/api/inventory/return-receipts")
						.header("Authorization", jwt).header("Idempotency-Key", "k1")
						.contentType(MediaType.APPLICATION_JSON).content(body()))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.receiptId").value(receiptId.toString()))
				.andExpect(jsonPath("$.status").value("CONFIRMED"));
		mvc.perform(get("/api/inventory/return-receipts/{id}", receiptId).header("Authorization", jwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].sellableQuantity").value(1));
		mvc.perform(get("/api/inventory/return-receipts").param("returnId", returnId.toString())
						.header("Authorization", jwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].returnId").value(returnId.toString()));
	}

	@Test
	void domainErrorsAndMalformedBodiesUseRagposShape() throws Exception {
		String jwt = "Bearer " + token("inventory.return.receive");
		doThrow(new DomainException(org.springframework.http.HttpStatus.CONFLICT, "RECEIVED_EXCEEDS_APPROVED", "x",
				java.util.Map.of("remainingAllowed", "1"))).when(receipts).receive(any(), any(), any(), any());
		mvc.perform(post("/api/inventory/return-receipts")
						.header("Authorization", jwt).header("Idempotency-Key", "k")
						.contentType(MediaType.APPLICATION_JSON).content(body()))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.errorCode").value("RECEIVED_EXCEEDS_APPROVED"))
				.andExpect(jsonPath("$.code").value("RECEIVED_EXCEEDS_APPROVED"))
				.andExpect(jsonPath("$.rejectionClass").value("DEFINITIVE_BUSINESS_REJECTION"))
				.andExpect(jsonPath("$.fieldErrors.remainingAllowed").value("1"));

		doThrow(new DomainException(org.springframework.http.HttpStatus.CONFLICT, "COUNT_LOCKED", "locked",
				java.util.Map.of("prod-1", "Đang kiểm kê"))).when(receipts).receive(any(), any(), any(), any());
		mvc.perform(post("/api/inventory/return-receipts")
						.header("Authorization", jwt).header("Idempotency-Key", "k")
						.contentType(MediaType.APPLICATION_JSON).content(body()))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.errorCode").value("COUNT_LOCKED"))
				.andExpect(jsonPath("$.code").value("COUNT_LOCKED"))
				.andExpect(jsonPath("$.rejectionClass").value("DEFINITIVE_BUSINESS_REJECTION"))
				.andExpect(jsonPath("$.fieldErrors['prod-1']").value("Đang kiểm kê"));

		doThrow(DomainException.conflict("IDEMPOTENCY_KEY_REUSED", "reused")).when(receipts).receive(any(), any(), any(), any());
		mvc.perform(post("/api/inventory/return-receipts")
						.header("Authorization", jwt).header("Idempotency-Key", "k")
						.contentType(MediaType.APPLICATION_JSON).content(body()))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REUSED"))
				.andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"))
				.andExpect(jsonPath("$.rejectionClass").value("IDEMPOTENCY_CONFLICT"));

		doThrow(DomainException.conflict("OPERATION_IN_PROGRESS", "busy")).when(receipts).receive(any(), any(), any(), any());
		mvc.perform(post("/api/inventory/return-receipts")
						.header("Authorization", jwt).header("Idempotency-Key", "k")
						.contentType(MediaType.APPLICATION_JSON).content(body()))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.errorCode").value("OPERATION_IN_PROGRESS"))
				.andExpect(jsonPath("$.code").value("OPERATION_IN_PROGRESS"))
				.andExpect(jsonPath("$.rejectionClass").value("IN_PROGRESS"));

		doThrow(DomainException.serviceUnavailable("ORDER_SERVICE_UNAVAILABLE", "down")).when(receipts).receive(any(), any(), any(), any());
		mvc.perform(post("/api/inventory/return-receipts")
						.header("Authorization", jwt).header("Idempotency-Key", "k")
						.contentType(MediaType.APPLICATION_JSON).content(body()))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.errorCode").value("ORDER_SERVICE_UNAVAILABLE"))
				.andExpect(jsonPath("$.code").value("ORDER_SERVICE_UNAVAILABLE"))
				.andExpect(jsonPath("$.rejectionClass").value("TRANSIENT_OR_UNCERTAIN"));

		mvc.perform(post("/api/inventory/return-receipts")
						.header("Authorization", jwt).header("Idempotency-Key", "k")
						.contentType(MediaType.APPLICATION_JSON).content("{bad"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"))
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
				.andExpect(jsonPath("$.rejectionClass").value("DEFINITIVE_BUSINESS_REJECTION"));
		mvc.perform(get("/api/inventory/return-receipts/not-a-uuid").header("Authorization", jwt))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
				.andExpect(jsonPath("$.rejectionClass").value("DEFINITIVE_BUSINESS_REJECTION"));
	}
}
