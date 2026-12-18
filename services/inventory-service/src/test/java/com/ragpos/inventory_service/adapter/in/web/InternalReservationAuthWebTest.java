package com.ragpos.inventory_service.adapter.in.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.command.ManageReservations;
import com.ragpos.inventory_service.application.port.out.ReservationStore.CommitLine;
import com.ragpos.inventory_service.application.port.out.ReservationStore.CommitResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationLine;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationView;
import java.math.BigDecimal;
import java.time.Instant;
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

/**
 * Reservation endpoints are guarded by the ragpos-common shared-secret filter; legacy /internal/inventory/** endpoints
 * keep the credential-map InternalServiceAuthInterceptor. Runs on H2 (test profile), no PostgreSQL needed.
 */
@org.springframework.test.context.TestPropertySource(properties = "inventory.count.expiry-scheduler-enabled=false")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InternalReservationAuthWebTest {

	private static final String SECRET = "test-internal-secret";

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private ManageReservations reservations;

	private final UUID tenantId = UUID.randomUUID();
	private final UUID orderId = UUID.randomUUID();
	private final UUID reservationId = UUID.randomUUID();

	private static final String RESERVE_BODY = """
			{"orderId":"%s","lines":[{"orderItemId":"%s","productId":"%s","quantity":2}]}
			""";

	private String reserveBody() {
		return RESERVE_BODY.formatted(orderId, UUID.randomUUID(), UUID.randomUUID());
	}

	private ReservationView view() {
		return new ReservationView(reservationId, orderId, "ACTIVE", Instant.parse("2030-01-01T00:15:00Z"), false, false,
				Instant.parse("2030-01-01T00:00:00Z"), null, null, null,
				List.of(new ReservationLine(UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("2"), null, null, null, null)));
	}

	@Test
	void reserveWithoutInternalTokenIs401AndNeverReachesService() throws Exception {
		mvc.perform(post("/internal/inventory/reservations")
						.header("X-Tenant-Id", tenantId.toString())
						.header("X-Source-Service", "order-service")
						.header("Idempotency-Key", "k1")
						.contentType(MediaType.APPLICATION_JSON)
						.content(reserveBody()))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.errorCode").value("INVALID_INTERNAL_TOKEN"));
		verify(reservations, never()).reserve(any(), any(), any(), any(), any());
	}

	@Test
	void wrongTokenOnSubPathsIs401() throws Exception {
		mvc.perform(get("/internal/inventory/reservations/{id}", reservationId)
						.header("X-Internal-Token", "wrong")
						.header("X-Tenant-Id", tenantId.toString())
						.header("X-Source-Service", "order-service"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.errorCode").value("INVALID_INTERNAL_TOKEN"));
		mvc.perform(post("/internal/inventory/reservations/{id}/commit", reservationId)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"orderId\":\"" + orderId + "\"}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void validSharedSecretPassesWithoutLegacyCredential() throws Exception {
		when(reservations.reserve(eq(tenantId), any(), eq("order-service"), eq("k1"), any())).thenReturn(view());
		mvc.perform(post("/internal/inventory/reservations")
						.header("X-Internal-Token", SECRET)
						.header("X-Tenant-Id", tenantId.toString())
						.header("X-Source-Service", "order-service")
						.header("Idempotency-Key", "k1")
						.contentType(MediaType.APPLICATION_JSON)
						.content(reserveBody()))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.reservationId").value(reservationId.toString()))
				.andExpect(jsonPath("$.status").value("ACTIVE"))
				.andExpect(jsonPath("$.expiresAt").value("2030-01-01T00:15:00Z"));

		UUID txId = UUID.randomUUID();
		UUID opId = UUID.randomUUID();
		UUID itemId = UUID.randomUUID();
		UUID productId = UUID.randomUUID();
		when(reservations.commit(eq(tenantId), any(), any(), eq(reservationId), any()))
				.thenReturn(new CommitResult(reservationId, orderId, opId, List.of(new CommitLine(itemId, productId, txId))));
		mvc.perform(post("/internal/inventory/reservations/{id}/commit", reservationId)
						.header("X-Internal-Token", SECRET)
						.header("X-Tenant-Id", tenantId.toString())
						.header("X-Source-Service", "order-service")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"orderId\":\"" + orderId + "\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.stockOperationId").value(opId.toString()))
				.andExpect(jsonPath("$.lines[0].transactionId").value(txId.toString()));
	}

	@Test
	void domainErrorsUseRagposErrorShape() throws Exception {
		when(reservations.release(eq(tenantId), any(), any(), eq(reservationId), any()))
				.thenThrow(DomainException.conflict("RESERVATION_COMMITTED", "x"));
		mvc.perform(post("/internal/inventory/reservations/{id}/release", reservationId)
						.header("X-Internal-Token", SECRET)
						.header("X-Tenant-Id", tenantId.toString())
						.header("X-Source-Service", "order-service")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"reason\":\"cancel\"}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.errorCode").value("RESERVATION_COMMITTED"));

		mvc.perform(get("/internal/inventory/reservations/not-a-uuid")
						.header("X-Internal-Token", SECRET)
						.header("X-Tenant-Id", tenantId.toString())
						.header("X-Source-Service", "order-service"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
	}

	@Test
	void missingTenantIs403() throws Exception {
		mvc.perform(get("/internal/inventory/reservations/{id}", reservationId)
						.header("X-Internal-Token", SECRET))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.errorCode").value("TENANT_REQUIRED"));
	}

	@Test
	void legacyInternalEndpointsStillRequireLegacyCredential() throws Exception {
		// The shared secret must not open legacy endpoints: the credential-map interceptor still answers.
		mvc.perform(get("/internal/inventory/operations/INIT_ZERO_BALANCE/k1")
						.header("X-Internal-Token", SECRET)
						.header("X-Tenant-Id", tenantId.toString())
						.header("X-Source-Service", "order-service"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INVALID_INTERNAL_CREDENTIAL"));
		mvc.perform(post("/internal/inventory/balances/initialize")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INVALID_INTERNAL_CREDENTIAL"));
	}

	@Test
	void tokenRequiresAnAllowedSource() throws Exception {
		mvc.perform(get("/internal/inventory/reservations/{id}", reservationId)
				.header("X-Internal-Token", SECRET).header("X-Tenant-Id", tenantId))
				.andExpect(status().isForbidden());
		mvc.perform(get("/internal/inventory/reservations/{id}", reservationId)
				.header("X-Internal-Token", SECRET).header("X-Tenant-Id", tenantId)
				.header("X-Source-Service", "product-service")).andExpect(status().isForbidden());
		verify(reservations, never()).get(any(), any());
	}

	@Test
	void mixedCredentialsMustNeverSelectTheTokenRoute() throws Exception {
		mvc.perform(get("/internal/inventory/reservations/{id}", reservationId)
				.header("X-Internal-Token", SECRET)
				.header("X-Internal-Service-Credential", UUID.randomUUID())
				.header("X-Tenant-Id", tenantId)
				.header("X-Source-Service", "order-service"))
				.andExpect(status().isUnauthorized());
		verify(reservations, never()).get(any(), any());
	}
}
