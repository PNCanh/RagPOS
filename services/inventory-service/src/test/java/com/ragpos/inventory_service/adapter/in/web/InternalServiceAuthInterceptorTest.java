package com.ragpos.inventory_service.adapter.in.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.inventory_service.domain.model.InventoryException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class InternalServiceAuthInterceptorTest {

	private static ServiceCallerVerifier verifierWith(Map<String, String> creds) {
		InternalAuthProperties props = new InternalAuthProperties();
		props.setCredentials(creds);
		return new CredentialMapServiceCallerVerifier(props);
	}

	@Test
	void failsClosedWhenUnconfiguredAndRejectsSelfAssertedHeaders() {
		var interceptor = new InternalServiceAuthInterceptor(verifierWith(Map.of()));
		MockHttpServletRequest req = new MockHttpServletRequest("POST", "/internal/inventory/balances/initialize");
		req.addHeader("X-Source-Service", "product-service");
		req.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "anything");

		InventoryException ex = assertThrows(InventoryException.class,
				() -> interceptor.preHandle(req, new MockHttpServletResponse(), new Object()));
		assertEquals(HttpStatus.UNAUTHORIZED, ex.status());
	}

	@Test
	void allowsOnlyStrictProductPhase1EndpointsAndBlocksOtherServicesOrRoutes() {
		var interceptor = new InternalServiceAuthInterceptor(verifierWith(Map.of(
				"product-service", "secret-prod",
				"order-service", "secret-ord")));

		// Allowed product endpoints
		for (String[] call : new String[][]{
				{"POST", "/internal/inventory/balances/initialize"},
				{"POST", "/internal/inventory/initial-stock"},
				{"GET", "/internal/inventory/operations/INIT_ZERO_BALANCE/init0-1"},
				{"GET", "/internal/inventory/operations/INITIAL_STOCK/init-pos-1"}
		}) {
			MockHttpServletRequest ok = new MockHttpServletRequest(call[0], call[1]);
			ok.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "secret-prod");
			assertTrue(interceptor.preHandle(ok, new MockHttpServletResponse(), new Object()));
		}

		// Forbidden: product-service looking up STOCK_IN or calling arbitrary internal endpoints
		MockHttpServletRequest badOp = new MockHttpServletRequest("GET", "/internal/inventory/operations/STOCK_IN/k1");
		badOp.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "secret-prod");
		InventoryException opEx = assertThrows(InventoryException.class,
				() -> interceptor.preHandle(badOp, new MockHttpServletResponse(), new Object()));
		assertEquals(HttpStatus.FORBIDDEN, opEx.status());

		// Forbidden: order-service calling product-only initial stock endpoint
		MockHttpServletRequest wrongCaller = new MockHttpServletRequest("POST", "/internal/inventory/initial-stock");
		wrongCaller.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "secret-ord");
		InventoryException callerEx = assertThrows(InventoryException.class,
				() -> interceptor.preHandle(wrongCaller, new MockHttpServletResponse(), new Object()));
		assertEquals(HttpStatus.FORBIDDEN, callerEx.status());

		// Allowed: order-service calling POS count-status endpoint
		MockHttpServletRequest orderCountStatus = new MockHttpServletRequest("POST", "/internal/inventory/products/count-status");
		orderCountStatus.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "secret-ord");
		assertTrue(interceptor.preHandle(orderCountStatus, new MockHttpServletResponse(), new Object()));

		// Forbidden: product-service calling order-service POS count-status endpoint
		MockHttpServletRequest prodCountStatus = new MockHttpServletRequest("POST", "/internal/inventory/products/count-status");
		prodCountStatus.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "secret-prod");
		InventoryException prodCountEx = assertThrows(InventoryException.class,
				() -> interceptor.preHandle(prodCountStatus, new MockHttpServletResponse(), new Object()));
		assertEquals(HttpStatus.FORBIDDEN, prodCountEx.status());

		// Forbidden: order-service calling arbitrary operation lookup
		MockHttpServletRequest orderLookup = new MockHttpServletRequest("GET", "/internal/inventory/operations/INITIAL_STOCK/k1");
		orderLookup.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "secret-ord");
		InventoryException ordLookupEx = assertThrows(InventoryException.class,
				() -> interceptor.preHandle(orderLookup, new MockHttpServletResponse(), new Object()));
		assertEquals(HttpStatus.FORBIDDEN, ordLookupEx.status());
	}
}
