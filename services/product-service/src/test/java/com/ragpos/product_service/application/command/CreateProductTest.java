package com.ragpos.product_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ragpos.product_service.application.port.out.ProductStore;
import com.ragpos.product_service.application.port.out.ProductStore.CreatePersistenceCommand;
import com.ragpos.product_service.application.port.out.ProductStore.CreatePersistenceResult;
import com.ragpos.product_service.application.port.out.ProductStore.ProductView;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductStatus;
import com.ragpos.product_service.domain.model.RejectionClass;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

class CreateProductTest {

	private final UUID tenantId = UUID.randomUUID();
	private final UUID actorId = UUID.randomUUID();
	private final ProductStore productStore = mock(ProductStore.class);
	private final InitialStockDispatcher dispatcher = mock(InitialStockDispatcher.class);
	private final CreateProduct createProduct = new CreateProduct(productStore, dispatcher);

	@Test
	void rejectsPositiveInitialStockWhenMissingInventoryStockInBeforeTouchingStore() {
		var cmd = new CreateProduct.Command(
				tenantId, actorId, Set.of("product.manage"), "key-pos-1",
				"Nước suối", null, "0012", "chai", new BigDecimal("10000"), null, new BigDecimal("5"));

		ProductException ex = assertThrows(ProductException.class, () -> createProduct.execute(cmd));
		assertEquals(HttpStatus.FORBIDDEN, ex.status());
		assertEquals("MISSING_STOCK_IN_PERMISSION", ex.code());
		assertEquals(RejectionClass.AUTH_OR_PERMISSION, ex.rejectionClass());
		verifyNoInteractions(productStore, dispatcher);
	}

	@Test
	void normalizesInputsCreatesZeroBalanceIntentAndDispatchesOutsideCreateTx() {
		UUID productId = UUID.randomUUID();
		ProductView createdView = sampleView(productId, "SP000001", "0012", InitialStockIntentType.ZERO_BALANCE_INIT, InitialStockStatus.PENDING, BigDecimal.ZERO);
		ProductView afterDispatch = sampleView(productId, "SP000001", "0012", InitialStockIntentType.ZERO_BALANCE_INIT, InitialStockStatus.SUCCEEDED, BigDecimal.ZERO);

		when(productStore.create(any())).thenReturn(new CreatePersistenceResult(createdView, true, "init0:" + productId + ":v1"));
		when(dispatcher.tryDispatchAfterCreate(tenantId, productId)).thenReturn(afterDispatch);

		var cmd = new CreateProduct.Command(
				tenantId, actorId, Set.of("product.manage"), "key-zero-1",
				"  Nước suối  ", "  ", " 0012 ", "CHAI", new BigDecimal("10000.00"), null, null);
		ProductView result = createProduct.execute(cmd);

		assertEquals(InitialStockStatus.SUCCEEDED, result.initialStockStatus());
		ArgumentCaptor<CreatePersistenceCommand> captor = ArgumentCaptor.forClass(CreatePersistenceCommand.class);
		verify(productStore).create(captor.capture());
		assertEquals("Nước suối", captor.getValue().productName());
		assertEquals("0012", captor.getValue().barcode());
		assertEquals("chai", captor.getValue().unitCode());
		assertEquals(0, captor.getValue().quantityScale());
		assertEquals(new BigDecimal("10000"), captor.getValue().sellingPrice());
		assertEquals(InitialStockIntentType.ZERO_BALANCE_INIT, captor.getValue().initialStockIntentType());
		assertEquals(BigDecimal.ZERO, captor.getValue().initialQuantity());
		verify(dispatcher).tryDispatchAfterCreate(tenantId, productId);
	}

	@Test
	void replayDoesNotRedispatchInventoryWhenAlreadyCreated() {
		UUID productId = UUID.randomUUID();
		ProductView liveReplayView = sampleView(productId, "SP000001", null, InitialStockIntentType.POSITIVE_INITIAL_STOCK, InitialStockStatus.SUCCEEDED, new BigDecimal("5"));
		when(productStore.create(any())).thenReturn(new CreatePersistenceResult(liveReplayView, false, "init-pos:" + productId + ":v1"));

		var cmd = new CreateProduct.Command(
				tenantId, actorId, Set.of("product.manage", "inventory.stock_in"), "key-replay",
				"Nước suối", null, null, "chai", new BigDecimal("10000"), null, new BigDecimal("5"));
		ProductView result = createProduct.execute(cmd);

		assertEquals(productId, result.productId());
		assertEquals(InitialStockStatus.SUCCEEDED, result.initialStockStatus());
		verify(dispatcher, never()).tryDispatchAfterCreate(any(), any());
	}

	private ProductView sampleView(
			UUID productId,
			String sku,
			String barcode,
			InitialStockIntentType intentType,
			InitialStockStatus intentStatus,
			BigDecimal initialQty) {
		return new ProductView(
				productId, tenantId, null, null, sku, barcode, "Nước suối", "chai", 0,
				new BigDecimal("10000"), "VND", ProductStatus.ACTIVE, 0L, Instant.EPOCH,
				actorId, Instant.EPOCH, Instant.EPOCH, intentType, intentStatus, initialQty, null, null);
	}
}
