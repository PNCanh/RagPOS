package com.ragpos.inventory_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ragpos.inventory_service.application.command.CompensateStockTransaction.Command;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.VoucherStore;
import com.ragpos.inventory_service.application.port.out.VoucherStore.OriginalTransactionInfo;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class CompensateStockTransactionTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID ownerId = UUID.randomUUID();
	private final UUID origTxId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();

	private final VoucherStore voucherStore = mock(VoucherStore.class);
	private final ProductCatalogClient productCatalog = mock(ProductCatalogClient.class);
	private final CompensateStockTransaction service = new CompensateStockTransaction(voucherStore, productCatalog);

	@Test
	void forbidsNonOwnerAndBlocksInitialStockOrSystemTransactions() {
		InventoryException nonOwner = assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, ownerId, false, origTxId, "c-1", new BigDecimal("5"), "CORRECTION", "Sai số")));
		assertEquals(HttpStatus.FORBIDDEN, nonOwner.status());
		verifyNoInteractions(voucherStore);

		// Initial stock cannot be compensated via K10-K11
		when(voucherStore.findTransactionForCompensation(tenantId, origTxId))
				.thenReturn(Optional.of(new OriginalTransactionInfo(
						origTxId, tenantId, productId, "STOCK_IN", new BigDecimal("10"), "chai", true, null)));
		InventoryException initBlocked = assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, ownerId, true, origTxId, "c-2", new BigDecimal("5"), "CORRECTION", "Sai số")));
		assertEquals("TRANSACTION_NOT_COMPENSABLE", initBlocked.code());

		// D4-06: Reject blank/whitespace/missing compensation reason without silent CORRECTION fallback
		InventoryException missingReasonCode = assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, ownerId, true, origTxId, "c-no-code", new BigDecimal("2"), "   ", "Nhập nhầm")));
		assertEquals("VALIDATION_ERROR", missingReasonCode.code());

		InventoryException missingReasonDetail = assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, ownerId, true, origTxId, "c-no-detail", new BigDecimal("2"), "CORRECTION", "   ")));
		assertEquals("VALIDATION_ERROR", missingReasonDetail.code());

		// Compensation-of-compensation cannot be created
		when(voucherStore.findTransactionForCompensation(tenantId, origTxId))
				.thenReturn(Optional.of(new OriginalTransactionInfo(
						origTxId, tenantId, productId, "STOCK_OUT", new BigDecimal("-4"), "chai", false, UUID.randomUUID())));
		InventoryException nestedBlocked = assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, ownerId, true, origTxId, "c-3", new BigDecimal("2"), "CORRECTION", "Kiểm thử bù")));
		assertEquals("TRANSACTION_NOT_COMPENSABLE", nestedBlocked.code());
	}

	@Test
	void rejectsQuantityExceedingOriginalAbsoluteDelta() {
		when(voucherStore.findTransactionForCompensation(tenantId, origTxId))
				.thenReturn(Optional.of(new OriginalTransactionInfo(
						origTxId, tenantId, productId, "STOCK_IN", new BigDecimal("10"), "chai", false, null)));
		when(productCatalog.getById(tenantId, productId)).thenReturn(Optional.of(new ProductSummary(
				productId, "SP1", null, "Nước suối", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE")));

		InventoryException exceeds = assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, ownerId, true, origTxId, "c-4", new BigDecimal("11"), "CORRECTION", "Bù quá")));
		assertEquals("COMPENSATION_EXCEEDS_ORIGINAL", exceeds.code());
	}
}
