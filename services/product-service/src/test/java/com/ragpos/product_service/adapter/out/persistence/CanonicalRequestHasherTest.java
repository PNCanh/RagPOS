package com.ragpos.product_service.adapter.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.ragpos.product_service.domain.model.ProductOperationType;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CanonicalRequestHasherTest {

	@Test
	void distinguishesOppositeEmptyBodyActionsOnSameOperationTypeAndResource() {
		UUID productId = UUID.randomUUID();
		String discontinueHash = CanonicalRequestHasher.hash(
				ProductOperationType.CHANGE_PRODUCT_STATUS, productId, "discontinue", Map.of());
		String reactivateHash = CanonicalRequestHasher.hash(
				ProductOperationType.CHANGE_PRODUCT_STATUS, productId, "reactivate", Map.of());
		assertNotEquals(discontinueHash, reactivateHash);
		assertEquals(64, discontinueHash.length());

		UUID categoryId = UUID.randomUUID();
		String deactivateHash = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_CATEGORY, categoryId, "deactivate", Map.of());
		String activateHash = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_CATEGORY, categoryId, "activate", Map.of());
		String updateHash = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_CATEGORY, categoryId, "update", Map.of());
		assertNotEquals(deactivateHash, activateHash);
		assertNotEquals(deactivateHash, updateHash);
		assertNotEquals(activateHash, updateHash);
	}

	@Test
	void distinguishesDifferentTargetResourcesWithSameActionAndPayload() {
		UUID catA = UUID.randomUUID();
		UUID catB = UUID.randomUUID();
		String hashA = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_CATEGORY, catA, "update", Map.of("categoryName", "Đồ uống"));
		String hashB = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_CATEGORY, catB, "update", Map.of("categoryName", "Đồ uống"));
		assertNotEquals(hashA, hashB);
	}

	@Test
	void distinguishesExplicitNullClearFromMissingKeyWhileNormalizingKeyOrderAndDecimalScale() {
		UUID productId = UUID.randomUUID();
		Map<String, Object> clearBarcode = new LinkedHashMap<>();
		clearBarcode.put("productName", "Nước suối");
		clearBarcode.put("sellingPrice", new BigDecimal("12500.00"));
		clearBarcode.put("barcode", null);

		Map<String, Object> keepBarcode = new LinkedHashMap<>();
		keepBarcode.put("sellingPrice", new BigDecimal("12500"));
		keepBarcode.put("productName", "Nước suối");

		Map<String, Object> clearBarcodeReordered = new LinkedHashMap<>();
		clearBarcodeReordered.put("barcode", null);
		clearBarcodeReordered.put("sellingPrice", new BigDecimal("12500"));
		clearBarcodeReordered.put("productName", "Nước suối");

		Map<String, Object> changeBarcode = new LinkedHashMap<>();
		changeBarcode.put("productName", "Nước suối");
		changeBarcode.put("sellingPrice", new BigDecimal("12500"));
		changeBarcode.put("barcode", "0012");

		String hClear1 = CanonicalRequestHasher.hash(ProductOperationType.UPDATE_PRODUCT, productId, "update", clearBarcode);
		String hClear2 = CanonicalRequestHasher.hash(ProductOperationType.UPDATE_PRODUCT, productId, "update", clearBarcodeReordered);
		String hKeep = CanonicalRequestHasher.hash(ProductOperationType.UPDATE_PRODUCT, productId, "update", keepBarcode);
		String hChange = CanonicalRequestHasher.hash(ProductOperationType.UPDATE_PRODUCT, productId, "update", changeBarcode);

		assertEquals(hClear1, hClear2);
		assertNotEquals(hClear1, hKeep);
		assertNotEquals(hClear1, hChange);
		assertNotEquals(hKeep, hChange);

		String listOrder1 = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_PRODUCT, productId, "update", Map.of("tags", List.of("a", "b")));
		String listOrder2 = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_PRODUCT, productId, "update", Map.of("tags", List.of("b", "a")));
		assertNotEquals(listOrder1, listOrder2);
	}
}
