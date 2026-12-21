package com.ragpos.inventory_service.application.port.out;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface ProductCatalogClient {

	Optional<ProductSummary> getById(UUID tenantId, UUID productId);

	Map<UUID, ProductSummary> findByIds(UUID tenantId, Collection<UUID> productIds);

	Optional<ProductSummary> findByBarcode(UUID tenantId, String barcode, boolean includeDiscontinued);

	List<ProductSummary> searchForInventory(UUID tenantId, String query, boolean includeDiscontinued, int limit);

	default List<ProductSummary> searchAllForInventory(UUID tenantId, String query, boolean includeDiscontinued) {
		return searchForInventory(tenantId, query, includeDiscontinued, 500);
	}

	record ProductSummary(
			UUID productId,
			String sku,
			String barcode,
			String productName,
			String unitCode,
			int quantityScale,
			BigDecimal sellingPrice,
			String currency,
			String status,
			Long version) {

		public ProductSummary(
				UUID productId,
				String sku,
				String barcode,
				String productName,
				String unitCode,
				int quantityScale,
				BigDecimal sellingPrice,
				String currency,
				String status) {
			this(productId, sku, barcode, productName, unitCode, quantityScale, sellingPrice, currency, status, null);
		}

		public boolean isDiscontinued() {
			return "DISCONTINUED".equalsIgnoreCase(status);
		}
	}
}
