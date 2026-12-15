package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.ReturnIncidentLinkPort;
import com.ragpos.inventory_service.application.port.out.StockCountStore;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CancelOutcome;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSessionView;
import com.ragpos.inventory_service.application.port.out.StockCountStore.ExtendOutcome;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OpenAndManageCountSessionTest {

	private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");
	private static final UUID USER_AN = UUID.fromString("00000000-0000-0000-0000-000000000101");
	private static final UUID USER_BINH = UUID.fromString("00000000-0000-0000-0000-000000000102");
	private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000100");
	private static final UUID PROD_X = UUID.fromString("00000000-0000-0000-0000-000000000201");
	private static final UUID PROD_Y = UUID.fromString("00000000-0000-0000-0000-000000000202");

	@Test
	void enforcesPermissionsProductMetadataT14HookAndOmitsCutoffOnHandFromOpenView() {
		StockCountStore store = mock(StockCountStore.class);
		ProductCatalogClient catalog = mock(ProductCatalogClient.class);
		ReturnIncidentLinkPort incidentPort = mock(ReturnIncidentLinkPort.class);
		Instant t0 = Instant.parse("2026-12-13T09:00:00Z");
		Clock clock = Clock.fixed(t0, ZoneOffset.UTC);

		OpenCountSession useCase = new OpenCountSession(store, catalog, incidentPort, clock);

		// Missing inventory.count permission -> 403
		InventoryException forbidden = assertThrows(
				InventoryException.class,
				() -> useCase.open(TENANT, USER_AN, Set.of("inventory.read"), PROD_X, "k-1", null, null));
		assertEquals(403, forbidden.status().value());

		// Missing Idempotency-Key -> 400
		InventoryException missingKey = assertThrows(
				InventoryException.class,
				() -> useCase.open(TENANT, USER_AN, Set.of("inventory.count"), PROD_X, "  ", null, null));
		assertEquals("MISSING_IDEMPOTENCY_KEY", missingKey.code());

		// Product not found -> 404
		when(catalog.getById(TENANT, PROD_X)).thenReturn(Optional.empty());
		InventoryException notFound = assertThrows(
				InventoryException.class,
				() -> useCase.open(TENANT, USER_AN, Set.of("inventory.count"), PROD_X, "k-2", null, null));
		assertEquals("PRODUCT_NOT_FOUND", notFound.code());

		// T14 invalid sourceIncidentId fails closed BEFORE touching store
		when(catalog.getById(TENANT, PROD_X)).thenReturn(Optional.of(
				new ProductSummary(PROD_X, "SP000001", "111", "Sữa tươi", "hop", 0, new BigDecimal("10000"), "VND", "ACTIVE")));
		UUID badIncident = UUID.randomUUID();
		doThrow(InventoryException.conflict("INCIDENT_PRODUCT_MISMATCH", "Sự cố không thuộc sản phẩm này."))
				.when(incidentPort).validateIncidentForProduct(TENANT, badIncident, PROD_X);
		assertThrows(
				InventoryException.class,
				() -> useCase.open(TENANT, USER_AN, Set.of("inventory.count"), PROD_X, "k-3", null, badIncident));
		verify(store, never()).openSession(any());

		// Valid open with sourceIncidentId -> returns view without cutoffOnHand (blind count SC08)
		UUID okIncident = UUID.randomUUID();
		UUID sid = UUID.randomUUID();
		CountSessionView created = new CountSessionView(
				sid, PROD_X, "OPEN", t0, t0.plusSeconds(900), 0, 2, null, null, okIncident, false);
		when(store.openSession(any())).thenReturn(created);

		CountSessionView result = useCase.open(
				TENANT, USER_AN, Set.of("inventory.count"), PROD_X, "k-4", null, okIncident);
		assertEquals(sid, result.sessionId());
		assertEquals(t0.plusSeconds(900), result.expiresAt());
		assertEquals(okIncident, result.sourceIncidentId());
		verify(store).expireOverdueForProductOrActor(TENANT, PROD_X, USER_AN, t0);
		verify(incidentPort).validateIncidentForProduct(TENANT, okIncident, PROD_X);
		assertFalse(
				java.util.Arrays.stream(CountSessionView.class.getRecordComponents())
						.anyMatch(c -> c.getName().toLowerCase().contains("onhand") || c.getName().toLowerCase().contains("cutoff")),
				"CountSessionView must NOT expose cutoffOnHand (blind count SC08)");
	}

	@Test
	void propagatesActiveReservationDuplicateUserAndPendingAdjustmentConflicts() {
		StockCountStore store = mock(StockCountStore.class);
		ProductCatalogClient catalog = mock(ProductCatalogClient.class);
		ReturnIncidentLinkPort incidentPort = mock(ReturnIncidentLinkPort.class);
		Clock clock = Clock.fixed(Instant.parse("2026-12-13T09:00:00Z"), ZoneOffset.UTC);

		when(catalog.getById(eq(TENANT), any())).thenReturn(Optional.of(
				new ProductSummary(PROD_Y, "SP000002", null, "Bánh mì", "cai", 0, new BigDecimal("5000"), "VND", "ACTIVE")));

		when(store.openSession(any()))
				.thenThrow(InventoryException.conflict("PRODUCT_HAS_ACTIVE_RESERVATION", "Có đơn đang giữ hàng."))
				.thenThrow(InventoryException.conflict("USER_ALREADY_HAS_OPEN_SESSION", "Đang có phiên kiểm kê khác."))
				.thenThrow(InventoryException.conflict("PRODUCT_HAS_PENDING_ADJUSTMENT", "Có yêu cầu điều chỉnh chờ duyệt."));

		OpenCountSession useCase = new OpenCountSession(store, catalog, incidentPort, clock);

		assertEquals("PRODUCT_HAS_ACTIVE_RESERVATION",
				assertThrows(InventoryException.class,
						() -> useCase.open(TENANT, USER_AN, Set.of("inventory.count"), PROD_Y, "k-a", null, null)).code());
		assertEquals("USER_ALREADY_HAS_OPEN_SESSION",
				assertThrows(InventoryException.class,
						() -> useCase.open(TENANT, USER_AN, Set.of("inventory.count"), PROD_Y, "k-b", null, null)).code());
		assertEquals("PRODUCT_HAS_PENDING_ADJUSTMENT",
				assertThrows(InventoryException.class,
						() -> useCase.open(TENANT, USER_BINH, Set.of("inventory.count"), PROD_Y, "k-c", null, null)).code());
	}

	@Test
	void throwsSessionExpiredAfterStoreCommitsExpiredOutcomeAndEnforcesCancelPermissions() {
		StockCountStore store = mock(StockCountStore.class);
		AtomicReference<Instant> nowRef = new AtomicReference<>(Instant.parse("2026-12-13T09:14:00Z"));
		Clock clock = new Clock() {
			@Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
			@Override public Clock withZone(java.time.ZoneId zone) { return this; }
			@Override public Instant instant() { return nowRef.get(); }
		};
		ManageCountSession manage = new ManageCountSession(store, clock);
		UUID sid = UUID.randomUUID();
		Instant opened = Instant.parse("2026-12-13T09:00:00Z");

		// 1. Valid extend #1
		CountSessionView ext1 = new CountSessionView(
				sid, PROD_X, "OPEN", opened, opened.plusSeconds(1500), 1, 2, null, null, null, false);
		when(store.extendSession(eq(TENANT), eq(USER_AN), eq(sid), eq("ext-1"), anyString(), any()))
				.thenReturn(new ExtendOutcome.Extended(ext1));
		CountSessionView res1 = manage.extend(TENANT, USER_AN, Set.of("inventory.count"), sid, "ext-1");
		assertEquals(1, res1.extensionCount());
		assertEquals(Instant.parse("2026-12-13T09:25:00Z"), res1.expiresAt());

		// 2. Late extend at 09:35:00 -> store commits EXPIRED and returns Expired outcome, service throws 409 SESSION_EXPIRED
		nowRef.set(opened.plusSeconds(2100));
		CountSessionView expiredView = new CountSessionView(
				sid, PROD_X, "EXPIRED", opened, opened.plusSeconds(2100), 2, 2, null, null, null, false);
		when(store.extendSession(eq(TENANT), eq(USER_AN), eq(sid), eq("ext-late"), anyString(), any()))
				.thenReturn(new ExtendOutcome.Expired(expiredView));
		InventoryException exExpired = assertThrows(
				InventoryException.class,
				() -> manage.extend(TENANT, USER_AN, Set.of("inventory.count"), sid, "ext-late"));
		assertEquals(409, exExpired.status().value());
		assertEquals("SESSION_EXPIRED", exExpired.code());

		// 3. Cancel without permission (neither inventory.count nor owner) -> 403
		assertEquals(403,
				assertThrows(InventoryException.class,
						() -> manage.cancel(TENANT, USER_BINH, false, Set.of("inventory.read"), sid, "Lý do", "can-1"))
						.status().value());

		// 4. Cancel returning Expired outcome also throws 409 SESSION_EXPIRED after commit
		when(store.cancelSession(eq(TENANT), eq(OWNER), eq(true), eq(sid), eq("Hủy"), eq("can-2"), anyString(), any()))
				.thenReturn(new CancelOutcome.Expired(expiredView));
		assertEquals("SESSION_EXPIRED",
				assertThrows(InventoryException.class,
						() -> manage.cancel(TENANT, OWNER, true, Set.of(), sid, "Hủy", "can-2")).code());

		// 5. Successful owner cancel returns CANCELLED
		CountSessionView cancelled = new CountSessionView(
				sid, PROD_X, "CANCELLED", opened, opened.plusSeconds(2100), 2, 2, null, null, null, false);
		when(store.cancelSession(eq(TENANT), eq(OWNER), eq(true), eq(sid), eq("Cần nhập gấp"), eq("can-3"), anyString(), any()))
				.thenReturn(new CancelOutcome.Cancelled(cancelled));
		assertEquals("CANCELLED",
				manage.cancel(TENANT, OWNER, true, Set.of(), sid, "Cần nhập gấp", "can-3").status());
	}
}
