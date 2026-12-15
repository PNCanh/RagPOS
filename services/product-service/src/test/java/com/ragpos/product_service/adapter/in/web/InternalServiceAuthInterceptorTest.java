package com.ragpos.product_service.adapter.in.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.RejectionClass;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class InternalServiceAuthInterceptorTest {

	private final CredentialMapServiceCallerVerifier verifier = new CredentialMapServiceCallerVerifier(Map.of(
			"inventory-service", "inv-secret-test-value",
			"order-service", "ord-secret-test-value",
			"report-service", "rep-secret-test-value"
	));

	private final InternalServiceAuthInterceptor interceptor = new InternalServiceAuthInterceptor(verifier);

	@Test
	void rejectsMissingOrInvalidCredentialWith401AndIgnoresSpoofedSourceHeader() {
		MockHttpServletRequest missing = new MockHttpServletRequest("GET", "/internal/products/lookup");
		missing.addHeader("X-Source-Service", "inventory-service");

		ProductException ex = assertThrows(ProductException.class,
				() -> interceptor.preHandle(missing, new MockHttpServletResponse(), new Object()));
		assertEquals(HttpStatus.UNAUTHORIZED, ex.status());
		assertEquals("INVALID_INTERNAL_CREDENTIAL", ex.code());
		assertEquals(RejectionClass.AUTH_OR_PERMISSION, ex.rejectionClass());
	}

	@Test
	void rejectsDisallowedCallerEvenWhenSpoofingAllowedSourceHeader() {
		MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/products/lookup");
		req.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "rep-secret-test-value");
		req.addHeader("X-Source-Service", "inventory-service");

		ProductException ex = assertThrows(ProductException.class,
				() -> interceptor.preHandle(req, new MockHttpServletResponse(), new Object()));
		assertEquals(HttpStatus.FORBIDDEN, ex.status());
		assertEquals("INTERNAL_SERVICE_FORBIDDEN", ex.code());
		assertEquals(RejectionClass.AUTH_OR_PERMISSION, ex.rejectionClass());
	}

	@Test
	void enforcesStrictEndpointAllowlistAndOrderActiveOnlyContract() {
		UUID productId = UUID.randomUUID();
		MockHttpServletRequest invById = new MockHttpServletRequest("GET", "/internal/products/" + productId);
		invById.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "inv-secret-test-value");
		assertTrue(interceptor.preHandle(invById, new MockHttpServletResponse(), new Object()));
		assertEquals(
				new ServiceCallerIdentity("inventory-service"),
				invById.getAttribute(ServiceCallerIdentity.REQUEST_ATTRIBUTE));

		MockHttpServletRequest invLookupDiscontinued = new MockHttpServletRequest("GET", "/internal/products/lookup");
		invLookupDiscontinued.setParameter("activeOnly", "false");
		invLookupDiscontinued.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "inv-secret-test-value");
		assertTrue(interceptor.preHandle(invLookupDiscontinued, new MockHttpServletResponse(), new Object()));

		MockHttpServletRequest ordBatchReq = new MockHttpServletRequest("POST", "/internal/products/batch-lookup");
		ordBatchReq.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "ord-secret-test-value");
		assertTrue(interceptor.preHandle(ordBatchReq, new MockHttpServletResponse(), new Object()));
		assertEquals(
				new ServiceCallerIdentity("order-service"),
				ordBatchReq.getAttribute(ServiceCallerIdentity.REQUEST_ATTRIBUTE));

		MockHttpServletRequest ordLookupActive = new MockHttpServletRequest("GET", "/internal/products/lookup");
		ordLookupActive.setParameter("activeOnly", "true");
		ordLookupActive.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "ord-secret-test-value");
		assertTrue(interceptor.preHandle(ordLookupActive, new MockHttpServletResponse(), new Object()));

		// Order service must not lookup discontinued products (activeOnly != true)
		MockHttpServletRequest ordLookupAll = new MockHttpServletRequest("GET", "/internal/products/lookup");
		ordLookupAll.setParameter("activeOnly", "false");
		ordLookupAll.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "ord-secret-test-value");
		assertThrows(ProductException.class,
				() -> interceptor.preHandle(ordLookupAll, new MockHttpServletResponse(), new Object()));

		// Arbitrary GET path under /internal/products/** is blocked
		MockHttpServletRequest arbitraryGet = new MockHttpServletRequest("GET", "/internal/products/export");
		arbitraryGet.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "inv-secret-test-value");
		assertThrows(ProductException.class,
				() -> interceptor.preHandle(arbitraryGet, new MockHttpServletResponse(), new Object()));
	}

	@Test
	void rejectsWriteEndpointsDuplicateCredentialsAndFailsClosedWhenUnconfigured() {
		UUID productId = UUID.randomUUID();
		MockHttpServletRequest writeReq = new MockHttpServletRequest("POST", "/internal/products/" + productId);
		writeReq.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "inv-secret-test-value");
		ProductException forbidden = assertThrows(ProductException.class,
				() -> interceptor.preHandle(writeReq, new MockHttpServletResponse(), new Object()));
		assertEquals(HttpStatus.FORBIDDEN, forbidden.status());
		assertEquals("INTERNAL_SERVICE_FORBIDDEN", forbidden.code());

		assertThrows(IllegalArgumentException.class, () -> new CredentialMapServiceCallerVerifier(Map.of(
				"inventory-service", "same-secret",
				"order-service", "same-secret"
		)));

		InternalServiceAuthInterceptor failClosedInterceptor =
				new InternalServiceAuthInterceptor(new CredentialMapServiceCallerVerifier(Map.of()));
		MockHttpServletRequest anyReq = new MockHttpServletRequest("GET", "/internal/products/lookup");
		anyReq.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "inv-secret-test-value");
		ProductException unauthorized = assertThrows(ProductException.class,
				() -> failClosedInterceptor.preHandle(anyReq, new MockHttpServletResponse(), new Object()));
		assertEquals(HttpStatus.UNAUTHORIZED, unauthorized.status());
	}
}
