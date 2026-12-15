package com.ragpos.inventory_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.BalanceStore.ThresholdUpdateResult;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

class ManageThresholdTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID ownerId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();

	private final BalanceStore balanceStore = mock(BalanceStore.class);
	private final ProductCatalogClient productCatalog = mock(ProductCatalogClient.class);
	private final ManageThreshold service = new ManageThreshold(balanceStore, productCatalog);

	@Test
	void forbidsNonOwnerAndDistinguishesZeroVsNullThresholdHash() {
		assertEquals(HttpStatus.FORBIDDEN, assertThrows(InventoryException.class,
				() -> service.update(tenantId, ownerId, false, productId, "k1", BigDecimal.TEN)).status());

		when(productCatalog.getById(tenantId, productId)).thenReturn(Optional.of(new ProductSummary(
				productId, "SP1", null, "Nước suối", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE")));
		when(balanceStore.updateThreshold(eq(tenantId), eq(productId), eq("chai"), eq(0), eq(ownerId), any(), any(), any()))
				.thenAnswer(inv -> new ThresholdUpdateResult(
						tenantId, productId, null, inv.getArgument(5), 1L, Instant.EPOCH));

		service.update(tenantId, ownerId, true, productId, "k-zero", BigDecimal.ZERO);
		service.update(tenantId, ownerId, true, productId, "k-null", null);

		ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
		verify(balanceStore, org.mockito.Mockito.times(2)).updateThreshold(
				eq(tenantId), eq(productId), eq("chai"), eq(0), eq(ownerId), any(), any(), hashCaptor.capture());
		assertNotEquals(hashCaptor.getAllValues().get(0), hashCaptor.getAllValues().get(1));
	}
}
