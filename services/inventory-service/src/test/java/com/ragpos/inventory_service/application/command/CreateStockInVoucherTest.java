package com.ragpos.inventory_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ragpos.inventory_service.application.command.CreateStockInVoucher.Command;
import com.ragpos.inventory_service.application.command.CreateStockInVoucher.LineInput;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.VoucherStore;
import com.ragpos.inventory_service.application.port.out.VoucherStore.VoucherResult;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.StockInReason;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class CreateStockInVoucherTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID actorId = UUID.randomUUID();
	private final UUID prodBottle = UUID.randomUUID();
	private final UUID prodKgDiscontinued = UUID.randomUUID();

	private final VoucherStore voucherStore = mock(VoucherStore.class);
	private final ProductCatalogClient productCatalog = mock(ProductCatalogClient.class);
	private final CreateStockInVoucher service = new CreateStockInVoucher(voucherStore, productCatalog);

	@Test
	void rejectsInitialStockReasonDuplicateLinesAndCollectsAllLineValidationErrors() {
		// Rejects INITIAL_STOCK reason for manual voucher (K04)
		assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, actorId, "k1", "INITIAL_STOCK", null, null, null,
				List.of(new LineInput(prodBottle, new BigDecimal("5"))))));

		// Rejects duplicate productId on voucher (K01)
		assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, actorId, "k2", "NEW_PURCHASE", null, null, null,
				List.of(new LineInput(prodBottle, BigDecimal.ONE), new LineInput(prodBottle, BigDecimal.TEN)))));

		// Multi-line validation accumulates ALL failing lines before throwing (K02)
		UUID missingId = UUID.randomUUID();
		when(productCatalog.findByIds(tenantId, List.of(prodBottle, missingId)))
				.thenReturn(Map.of(prodBottle, new ProductSummary(
						prodBottle, "SP1", null, "Nước suối", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE")));

		InventoryException multiErr = assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, actorId, "k3", "NEW_PURCHASE", null, "NCC A", null,
				List.of(new LineInput(prodBottle, new BigDecimal("1.5")), new LineInput(missingId, BigDecimal.ONE)))));
		assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, multiErr.status());
		assertEquals(2, multiErr.lineErrors().size());
		assertEquals("INVALID_QUANTITY_SCALE", multiErr.lineErrors().get(0).code());
		assertEquals("PRODUCT_NOT_FOUND", multiErr.lineErrors().get(1).code());
		verifyNoInteractions(voucherStore);
	}

	@Test
	void allowsDiscontinuedProductsForStockInAndDelegatesNormalizedCommand() {
		when(productCatalog.findByIds(tenantId, List.of(prodKgDiscontinued)))
				.thenReturn(Map.of(prodKgDiscontinued, new ProductSummary(
						prodKgDiscontinued, "SP2", "0012", "Gạo ST25", "kg", 3,
						new BigDecimal("25000"), "VND", "DISCONTINUED")));
		VoucherResult expected = new VoucherResult(
				UUID.randomUUID(), "PK-IN-000001", "STOCK_IN", StockInReason.REPLENISHMENT.name(),
				null, null, "Nhập bổ sung hàng cũ", actorId, Instant.EPOCH, null, List.of(), false);
		when(voucherStore.createStockInVoucher(any())).thenReturn(expected);

		VoucherResult res = service.execute(new Command(
				tenantId, actorId, "k-ok", "REPLENISHMENT", null, null, "Nhập bổ sung hàng cũ",
				List.of(new LineInput(prodKgDiscontinued, new BigDecimal("2.5")))));
		assertEquals("PK-IN-000001", res.voucherCode());
	}
}
