package com.ragpos.inventory_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.BalanceStore.PositiveInitResult;
import com.ragpos.inventory_service.application.port.out.BalanceStore.ZeroBalanceResult;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class InitializeProductBalanceTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();
	private final UUID actorId = UUID.randomUUID();

	private final BalanceStore balanceStore = mock(BalanceStore.class);
	private final ProductCatalogClient productCatalog = mock(ProductCatalogClient.class);
	private final InitializeProductBalance service = new InitializeProductBalance(balanceStore, productCatalog);

	@Test
	void validatesUnitScaleBeforeOpeningPersistenceForPositiveInitialStock() {
		when(productCatalog.getById(tenantId, productId)).thenReturn(Optional.of(new ProductSummary(
				productId, "SP000001", null, "Nước suối", "chai", 0,
				new BigDecimal("10000"), "VND", "ACTIVE")));

		InventoryException badScale = assertThrows(InventoryException.class,
				() -> service.recordPositiveInitialStock(
						tenantId, productId, actorId, new BigDecimal("1.5"), "init-pos-1", "product-service"));
		assertEquals(HttpStatus.BAD_REQUEST, badScale.status());
		assertEquals("INVALID_QUANTITY_SCALE", badScale.code());
		verifyNoInteractions(balanceStore);
	}

	@Test
	void allowsDiscontinuedProductInitialStockAndDelegatesToStore() {
		UUID voucherId = UUID.randomUUID();
		when(productCatalog.getById(tenantId, productId)).thenReturn(Optional.of(new ProductSummary(
				productId, "SP000002", "0012", "Gạo", "kg", 3,
				new BigDecimal("25000"), "VND", "DISCONTINUED")));
		when(balanceStore.recordPositiveInitialStock(
				eq(tenantId), eq(productId), eq(actorId), eq(new BigDecimal("2.500")),
				eq("kg"), eq(3), eq("init-pos-2"), any(), eq("product-service")))
				.thenReturn(new PositiveInitResult(
						tenantId, productId, "INITIAL_STOCK", "SUCCEEDED", "init-pos-2",
						voucherId, "PK-INIT-000001", new BigDecimal("2.500"), true));

		PositiveInitResult result = service.recordPositiveInitialStock(
				tenantId, productId, actorId, new BigDecimal("2.5"), "init-pos-2", "product-service");
		assertEquals(voucherId, result.voucherId());
		assertEquals(new BigDecimal("2.500"), result.onHandQuantity());
	}

	@Test
	void rejectsMissingOrCrossTenantProductOnZeroBalanceInit() {
		when(productCatalog.getById(tenantId, productId)).thenReturn(Optional.empty());
		InventoryException notFound = assertThrows(InventoryException.class,
				() -> service.initializeZeroBalance(tenantId, productId, "init0-1", "product-service"));
		assertEquals(HttpStatus.NOT_FOUND, notFound.status());

		when(productCatalog.getById(tenantId, productId)).thenReturn(Optional.of(new ProductSummary(
				productId, "SP000001", null, "Nước suối", "chai", 0,
				new BigDecimal("10000"), "VND", "ACTIVE")));
		when(balanceStore.initializeZeroBalance(
				eq(tenantId), eq(productId), eq("chai"), eq(0), eq("init0-1"), any(), eq("product-service")))
				.thenReturn(new ZeroBalanceResult(tenantId, productId, "INIT_ZERO_BALANCE", "SUCCEEDED", "init0-1", true));

		ZeroBalanceResult res = service.initializeZeroBalance(tenantId, productId, "init0-1", "product-service");
		assertEquals("SUCCEEDED", res.status());
		verify(balanceStore).initializeZeroBalance(
				eq(tenantId), eq(productId), eq("chai"), eq(0), eq("init0-1"), any(), eq("product-service"));
	}
}
