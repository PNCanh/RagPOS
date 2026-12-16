package com.ragpos.product_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ragpos.product_service.application.port.out.ProductStore;
import com.ragpos.product_service.application.port.out.ProductStore.ChangeStatusPersistenceCommand;
import com.ragpos.product_service.application.port.out.ProductStore.ExportFilter;
import com.ragpos.product_service.application.port.out.ProductStore.ProductExportRow;
import com.ragpos.product_service.application.port.out.ProductStore.UpdatePersistenceCommand;
import com.ragpos.product_service.application.query.QueryProducts;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductStatus;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class UpdateProductTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID actorId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();
	private final ProductStore store = mock(ProductStore.class);
	private final UpdateProduct updateProduct = new UpdateProduct(store);

	@Test
	void hashesKeepBarcodeClearBarcodeAndChangeBarcodeDifferentlyPerD207() {
		updateProduct.update(new UpdateProduct.UpdateCommand(
				tenantId, actorId, productId, 0L, "k1", "Nước suối", false, null, false, null, new BigDecimal("10000")));
		updateProduct.update(new UpdateProduct.UpdateCommand(
				tenantId, actorId, productId, 0L, "k1", "Nước suối", true, null, false, null, new BigDecimal("10000")));
		updateProduct.update(new UpdateProduct.UpdateCommand(
				tenantId, actorId, productId, 0L, "k1", "Nước suối", true, "0012", false, null, new BigDecimal("10000")));

		ArgumentCaptor<UpdatePersistenceCommand> captor = ArgumentCaptor.forClass(UpdatePersistenceCommand.class);
		verify(store, times(3)).update(captor.capture());
		List<UpdatePersistenceCommand> cmds = captor.getAllValues();

		String keepHash = cmds.get(0).requestHash();
		String clearHash = cmds.get(1).requestHash();
		String changeHash = cmds.get(2).requestHash();

		assertNotEquals(keepHash, clearHash);
		assertNotEquals(clearHash, changeHash);
		assertNotEquals(keepHash, changeHash);
	}

	@Test
	void hashesDiscontinueAndReactivateDifferentlyAndRejectsMissingExpectedVersion() {
		assertThrows(ProductException.class, () -> updateProduct.changeStatus(
				tenantId, actorId, productId, ProductStatus.DISCONTINUED, null, "k-stat"));

		updateProduct.changeStatus(tenantId, actorId, productId, ProductStatus.DISCONTINUED, 1L, "k-stat");
		updateProduct.changeStatus(tenantId, actorId, productId, ProductStatus.ACTIVE, 1L, "k-stat");

		ArgumentCaptor<ChangeStatusPersistenceCommand> captor = ArgumentCaptor.forClass(ChangeStatusPersistenceCommand.class);
		verify(store, times(2)).changeStatus(captor.capture());
		assertNotEquals(captor.getAllValues().get(0).requestHash(), captor.getAllValues().get(1).requestHash());
	}

	@Test
	void sanitizesFormulaInjectionInExportRowsWhilePreservingLeadingZeros() {
		when(store.exportAll(any(ExportFilter.class))).thenReturn(List.of(
				new ProductExportRow("SP000001", "00123", "=CMD|' /C calc'!A0", "+DanhMuc", "chai",
						new BigDecimal("10000"), "VND", ProductStatus.ACTIVE)
		));
		QueryProducts queryProducts = new QueryProducts(store);
		List<ProductExportRow> rows = queryProducts.export(tenantId, null, null, null);
		assertEquals(1, rows.size());
		assertEquals("SP000001", rows.getFirst().sku());
		assertEquals("00123", rows.getFirst().barcode());
		assertEquals("'=CMD|' /C calc'!A0", rows.getFirst().productName());
		assertEquals("'+DanhMuc", rows.getFirst().categoryName());
	}
}
