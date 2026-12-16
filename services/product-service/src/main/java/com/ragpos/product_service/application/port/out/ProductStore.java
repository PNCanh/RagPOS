package com.ragpos.product_service.application.port.out;

import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.InitialStockStatus;
import com.ragpos.product_service.domain.model.ProductStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface ProductStore {

	CreatePersistenceResult create(CreatePersistenceCommand command);

	ProductView update(UpdatePersistenceCommand command);

	ProductView changeStatus(ChangeStatusPersistenceCommand command);

	PagedResult<ProductView> search(SearchFilter filter);

	Optional<ProductDetailView> findDetail(UUID tenantId, UUID productId, int maxChanges);

	List<ProductExportRow> exportAll(ExportFilter filter);

	Optional<ProductSnapshot> findInternalById(UUID tenantId, UUID productId);

	Map<UUID, ProductSnapshot> batchLookup(UUID tenantId, Collection<UUID> productIds);

	List<ProductSnapshot> internalLookup(UUID tenantId, String query, String barcode, boolean activeOnly, int limit);

	CatalogPage internalCatalogPage(UUID tenantId, String query, boolean activeOnly, UUID afterProductId, int size);

	record CreatePersistenceCommand(
			UUID tenantId,
			UUID actorUserId,
			String requestKey,
			String requestHash,
			String productName,
			String manualSku,
			String barcode,
			String unitCode,
			int quantityScale,
			BigDecimal sellingPrice,
			UUID categoryId,
			InitialStockIntentType initialStockIntentType,
			BigDecimal initialQuantity) {
	}

	record CreatePersistenceResult(
			ProductView product,
			boolean newlyCreated,
			String stockInRequestKey) {
	}

	record UpdatePersistenceCommand(
			UUID tenantId,
			UUID actorUserId,
			UUID productId,
			long expectedVersion,
			String requestKey,
			String requestHash,
			String productName,
			boolean updateBarcode,
			String barcode,
			boolean updateCategory,
			UUID categoryId,
			BigDecimal sellingPrice) {
	}

	record ChangeStatusPersistenceCommand(
			UUID tenantId,
			UUID actorUserId,
			UUID productId,
			ProductStatus targetStatus,
			long expectedVersion,
			String requestKey,
			String requestHash) {
	}

	record SearchFilter(
			UUID tenantId,
			String query,
			UUID categoryId,
			ProductStatus status,
			int page,
			int size) {
	}

	record ExportFilter(
			UUID tenantId,
			String query,
			UUID categoryId,
			ProductStatus status) {
	}

	record ProductView(
			UUID productId,
			UUID tenantId,
			UUID categoryId,
			String categoryName,
			String sku,
			String barcode,
			String productName,
			String unitCode,
			int quantityScale,
			BigDecimal sellingPrice,
			String currency,
			ProductStatus status,
			long version,
			Instant priceUpdatedAt,
			UUID modifiedBy,
			Instant createdAt,
			Instant updatedAt,
			InitialStockIntentType initialStockIntentType,
			InitialStockStatus initialStockStatus,
			BigDecimal initialQuantity,
			UUID inventoryVoucherId,
			String initialStockLastError) {
	}

	record ProductChangeLogView(
			UUID logId,
			String action,
			String beforeData,
			String afterData,
			UUID actorUserId,
			Instant occurredAt) {
	}

	record ProductDetailView(
			ProductView product,
			List<ProductChangeLogView> recentChanges) {
	}

	record ProductSnapshot(
			UUID productId,
			UUID tenantId,
			String sku,
			String barcode,
			String productName,
			String unitCode,
			int quantityScale,
			BigDecimal sellingPrice,
			String currency,
			ProductStatus status,
			long version,
			Instant priceUpdatedAt) {
	}

	record CatalogPage(
			List<ProductSnapshot> items,
			UUID nextAfterProductId,
			boolean hasMore) {
	}

	record ProductExportRow(
			String sku,
			String barcode,
			String productName,
			String categoryName,
			String unitCode,
			BigDecimal sellingPrice,
			String currency,
			ProductStatus status) {
	}

	record PagedResult<T>(
			List<T> items,
			int page,
			int size,
			long totalElements,
			int totalPages) {
	}
}
