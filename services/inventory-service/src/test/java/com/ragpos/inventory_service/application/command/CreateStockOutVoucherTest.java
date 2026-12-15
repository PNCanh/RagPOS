package com.ragpos.inventory_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ragpos.inventory_service.application.command.CreateStockOutVoucher.Command;
import com.ragpos.inventory_service.application.command.CreateStockOutVoucher.LineInput;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.VoucherStore;
import com.ragpos.inventory_service.application.port.out.VoucherStore.VoucherResult;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class CreateStockOutVoucherTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID actorId = UUID.randomUUID();
	private final UUID prodId = UUID.randomUUID();

	private final VoucherStore voucherStore = mock(VoucherStore.class);
	private final ProductCatalogClient productCatalog = mock(ProductCatalogClient.class);
	private final CreateStockOutVoucher service = new CreateStockOutVoucher(voucherStore, productCatalog);

	@Test
	void requiresOtherDetailAndValidatesLineScaleBeforeStore() {
		assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, actorId, "ko-1", "OTHER", "  ", null,
				List.of(new LineInput(prodId, BigDecimal.ONE)))));

		when(productCatalog.findByIds(tenantId, List.of(prodId)))
				.thenReturn(Map.of(prodId, new ProductSummary(
						prodId, "SP1", null, "Nước suối", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE")));

		InventoryException badScale = assertThrows(InventoryException.class, () -> service.execute(new Command(
				tenantId, actorId, "ko-2", "DAMAGED", "Vỡ chai", null,
				List.of(new LineInput(prodId, new BigDecimal("0.5"))))));
		assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, badScale.status());
		assertEquals(1, badScale.lineErrors().size());
		verifyNoInteractions(voucherStore);
	}

	@Test
	void createsDamagedStockOutWithAlertId() {
		UUID alertId = UUID.randomUUID();
		when(productCatalog.findByIds(tenantId, List.of(prodId)))
				.thenReturn(Map.of(prodId, new ProductSummary(
						prodId, "SP1", null, "Nước suối", "chai", 0, new BigDecimal("10000"), "VND", "ACTIVE")));
		when(voucherStore.createStockOutVoucher(any())).thenReturn(new VoucherResult(
				UUID.randomUUID(), "PK-OUT-000001", "STOCK_OUT", "DAMAGED", "Hư hỏng kho",
				null, null, actorId, Instant.EPOCH, alertId, List.of(), false));

		VoucherResult res = service.execute(new Command(
				tenantId, actorId, "ko-ok", "DAMAGED", "Hư hỏng kho", null,
				List.of(new LineInput(prodId, new BigDecimal("3")))));
		assertEquals(alertId, res.alertId());
	}
}
