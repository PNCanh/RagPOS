package com.ragpos.product_service.application.query;

import com.ragpos.product_service.application.port.out.ProductStore;
import com.ragpos.product_service.application.port.out.ProductStore.CatalogPage;
import com.ragpos.product_service.application.port.out.ProductStore.ExportFilter;
import com.ragpos.product_service.application.port.out.ProductStore.PagedResult;
import com.ragpos.product_service.application.port.out.ProductStore.ProductDetailView;
import com.ragpos.product_service.application.port.out.ProductStore.ProductExportRow;
import com.ragpos.product_service.application.port.out.ProductStore.ProductSnapshot;
import com.ragpos.product_service.application.port.out.ProductStore.ProductView;
import com.ragpos.product_service.application.port.out.ProductStore.SearchFilter;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductStatus;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Product read/query/export/internal lookup use case (FR-PROD07, FR-PROD08, P16).
 */
@Service
public class QueryProducts {

	public static final int DEFAULT_PAGE_SIZE = 20;
	public static final int MAX_PAGE_SIZE = 100;
	public static final int DEFAULT_DETAIL_CHANGES = 20;
	public static final int MAX_INTERNAL_LOOKUP_LIMIT = 100;

	private final ProductStore productStore;

	public QueryProducts(ProductStore productStore) {
		this.productStore = productStore;
	}

	public PagedResult<ProductView> search(
			UUID tenantId,
			String query,
			UUID categoryId,
			ProductStatus status,
			int page,
			int size) {
		int safePage = Math.max(0, page);
		int safeSize = size <= 0 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
		String normalizedQuery = query == null || query.isBlank() ? null : query.trim();
		return productStore.search(new SearchFilter(tenantId, normalizedQuery, categoryId, status, safePage, safeSize));
	}

	public ProductDetailView getDetail(UUID tenantId, UUID productId) {
		return productStore.findDetail(tenantId, productId, DEFAULT_DETAIL_CHANGES)
				.orElseThrow(() -> ProductException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm."));
	}

	/**
	 * P16: Exports all filtered rows across pages (exact 8 Product columns) with spreadsheet formula neutralization.
	 */
	public List<ProductExportRow> export(UUID tenantId, String query, UUID categoryId, ProductStatus status) {
		String normalizedQuery = query == null || query.isBlank() ? null : query.trim();
		return productStore.exportAll(new ExportFilter(tenantId, normalizedQuery, categoryId, status))
				.stream()
				.map(row -> new ProductExportRow(
						sanitizeSpreadsheetCell(row.sku()),
						sanitizeSpreadsheetCell(row.barcode()),
						sanitizeSpreadsheetCell(row.productName()),
						sanitizeSpreadsheetCell(row.categoryName()),
						row.unitCode(),
						row.sellingPrice(),
						row.currency(),
						row.status()))
				.toList();
	}

	public ProductSnapshot getInternalById(UUID tenantId, UUID productId) {
		return productStore.findInternalById(tenantId, productId)
				.orElseThrow(() -> ProductException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm."));
	}

	public Map<UUID, ProductSnapshot> batchLookup(UUID tenantId, Collection<UUID> productIds) {
		if (productIds == null || productIds.isEmpty()) {
			return Map.of();
		}
		return productStore.batchLookup(tenantId, productIds);
	}

	public List<ProductSnapshot> internalLookup(
			UUID tenantId,
			String query,
			String barcode,
			boolean activeOnly,
			int limit) {
		int safeLimit = limit <= 0 ? 50 : Math.min(limit, MAX_INTERNAL_LOOKUP_LIMIT);
		String normalizedQuery = query == null || query.isBlank() ? null : query.trim();
		String normalizedBarcode = barcode == null || barcode.isBlank() ? null : barcode.trim();
		return productStore.internalLookup(tenantId, normalizedQuery, normalizedBarcode, activeOnly, safeLimit);
	}

	/**
	 * Keyset-paginated internal catalog scan (D4-02) so Inventory fetches full catalogs reliably
	 * across stable pages without 100-item truncation or N+1 per-product calls.
	 */
	public CatalogPage internalCatalogPage(
			UUID tenantId,
			String query,
			boolean activeOnly,
			UUID afterProductId,
			int size) {
		int safeSize = size <= 0 ? 200 : Math.min(size, 500);
		String normalizedQuery = query == null || query.isBlank() ? null : query.trim();
		return productStore.internalCatalogPage(tenantId, normalizedQuery, activeOnly, afterProductId, safeSize);
	}

	/**
	 * Prevents CSV/Excel formula injection (FR-PROD08) while preserving leading zeros and null values.
	 */
	public static String sanitizeSpreadsheetCell(String value) {
		if (value == null || value.isEmpty()) {
			return value;
		}
		char first = value.charAt(0);
		if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
			return "'" + value;
		}
		return value;
	}
}
