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

		// Allowed: order-service Phase 3 reservation endpoints & 3 order operation lookups
		String rid = "00000000-0000-0000-0000-000000000001";
		for (String[] call : new String[][]{
				{"POST", "/internal/inventory/reservations"},
				{"POST", "/internal/inventory/reservations/" + rid + "/release"},
				{"POST", "/internal/inventory/reservations/" + rid + "/issue"},
				{"POST", "/internal/inventory/reservations/" + rid + "/late-payment-alert"},
				{"GET", "/internal/inventory/reservations/by-order/" + rid},
				{"GET", "/internal/inventory/operations/RESERVE_ORDER/k1"},
				{"GET", "/internal/inventory/operations/RELEASE_RESERVATION/k2"},
				{"GET", "/internal/inventory/operations/ISSUE_ORDER/k3"}
		}) {
			MockHttpServletRequest okOrd = new MockHttpServletRequest(call[0], call[1]);
			okOrd.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "secret-ord");
			assertTrue(interceptor.preHandle(okOrd, new MockHttpServletResponse(), new Object()));
		}

		// Forbidden: product-service on order-service Phase 3 routes
		for (String[] call : new String[][]{
				{"POST", "/internal/inventory/reservations"},
				{"GET", "/internal/inventory/operations/RESERVE_ORDER/k1"},
				{"POST", "/internal/inventory/reservations/" + rid + "/late-payment-alert"}
		}) {
			MockHttpServletRequest prodBlocked = new MockHttpServletRequest(call[0], call[1]);
			prodBlocked.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "secret-prod");
			InventoryException ex = assertThrows(InventoryException.class,
					() -> interceptor.preHandle(prodBlocked, new MockHttpServletResponse(), new Object()));
			assertEquals(HttpStatus.FORBIDDEN, ex.status());
		}

		// payment-service allowed ONLY on late-payment-alert
		var paymentVerifier = verifierWith(Map.of(
				"payment-service", "secret-pay",
				"order-service", "secret-ord"));
		var payInterceptor = new InternalServiceAuthInterceptor(paymentVerifier);
		MockHttpServletRequest payAllowed = new MockHttpServletRequest(
				"POST", "/internal/inventory/reservations/" + rid + "/late-payment-alert");
		payAllowed.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "secret-pay");
		assertTrue(payInterceptor.preHandle(payAllowed, new MockHttpServletResponse(), new Object()));

		MockHttpServletRequest payBlocked = new MockHttpServletRequest("POST", "/internal/inventory/reservations");
		payBlocked.addHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER, "secret-pay");
		InventoryException payBlockedEx = assertThrows(InventoryException.class,
				() -> payInterceptor.preHandle(payBlocked, new MockHttpServletResponse(), new Object()));
		assertEquals(HttpStatus.FORBIDDEN, payBlockedEx.status());
	}
}
