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
	void producesIdenticalHashForEquivalentCanonicalPayloadsRegardlessOfKeyOrderNullsAndDecimalScale() {
		UUID productId = UUID.randomUUID();
		Map<String, Object> payload1 = new LinkedHashMap<>();
		payload1.put("productName", "Nước suối");
		payload1.put("sellingPrice", new BigDecimal("12500.00"));
		payload1.put("barcode", null);

		Map<String, Object> payload2 = new LinkedHashMap<>();
		payload2.put("sellingPrice", new BigDecimal("12500"));
		payload2.put("productName", "Nước suối");

		String hash1 = CanonicalRequestHasher.hash(ProductOperationType.UPDATE_PRODUCT, productId, "update", payload1);
		String hash2 = CanonicalRequestHasher.hash(ProductOperationType.UPDATE_PRODUCT, productId, "update", payload2);
		assertEquals(hash1, hash2);

		String listOrder1 = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_PRODUCT, productId, "update", Map.of("tags", List.of("a", "b")));
		String listOrder2 = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_PRODUCT, productId, "update", Map.of("tags", List.of("b", "a")));
		assertNotEquals(listOrder1, listOrder2);
	}
}
