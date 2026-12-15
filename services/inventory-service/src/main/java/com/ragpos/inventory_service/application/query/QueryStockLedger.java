package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.application.port.out.LedgerQueryStore;
import com.ragpos.inventory_service.application.port.out.LedgerQueryStore.LedgerFilter;
import com.ragpos.inventory_service.application.port.out.LedgerQueryStore.LedgerTransactionRow;
import com.ragpos.inventory_service.application.port.out.LedgerQueryStore.PagedLedgerResult;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Stock ledger query service (Plan 02 Task 8, FR-INV07, K18).
 */
@Service
public class QueryStockLedger {

	private final LedgerQueryStore ledgerStore;
	private final ProductCatalogClient productCatalog;

	public QueryStockLedger(LedgerQueryStore ledgerStore, ProductCatalogClient productCatalog) {
		this.ledgerStore = ledgerStore;
		this.productCatalog = productCatalog;
	}

	public PagedLedgerView search(LedgerFilter filter) {
		PagedLedgerResult page = ledgerStore.findTransactions(filter);
		List<UUID> productIds = page.items().stream().map(LedgerTransactionRow::productId).distinct().toList();
		Map<UUID, ProductSummary> catalog = productIds.isEmpty()
				? Map.of()
				: productCatalog.findByIds(filter.tenantId(), productIds);

		List<LedgerEntryView> enriched = page.items().stream()
				.map(row -> toView(row, catalog.get(row.productId())))
				.toList();
		return new PagedLedgerView(enriched, page.page(), page.size(), page.totalElements(), page.totalPages());
	}

	public LedgerEntryView getDetail(UUID tenantId, UUID transactionId) {
		LedgerTransactionRow row = ledgerStore.findById(tenantId, transactionId)
				.orElseThrow(() -> InventoryException.notFound("TRANSACTION_NOT_FOUND", "Không tìm thấy giao dịch trong hộ kinh doanh."));
		ProductSummary product = productCatalog.getById(tenantId, row.productId()).orElse(null);
		return toView(row, product);
	}

	private static LedgerEntryView toView(LedgerTransactionRow r, ProductSummary product) {
		boolean canCompensate = !r.isInitialStock()
				&& ("STOCK_IN".equals(r.movementType()) || "STOCK_OUT".equals(r.movementType()))
				&& r.compensatesTransactionId() == null
				&& r.compensatedByTransactionId() == null;
		List<UUID> compByIds = r.compensatedByTransactionId() == null
				? List.of()
				: List.of(r.compensatedByTransactionId());
		return new LedgerEntryView(
				r.transactionId(),
				r.productId(),
				product == null ? null : product.sku(),
				product == null ? null : product.productName(),
				r.movementType(),
				r.deltaQuantity(),
				r.beforeOnHand(),
				r.afterOnHand(),
				r.beforeReserved(),
				r.afterReserved(),
				r.unitCode(),
				r.quantityScale(),
				r.voucherId(),
				r.voucherCode(),
				r.voucherType(),
				r.sourceName(),
				r.note(),
				r.isInitialStock(),
				r.reasonCode(),
				r.reasonDetail(),
				r.compensatesTransactionId(),
				r.compensatedByTransactionId(),
				compByIds,
				canCompensate,
				r.referenceId(),
				r.referenceType(),
				r.actorUserId(),
				r.sourceService(),
				r.createdAt());
	}

	public record LedgerEntryView(
			UUID transactionId,
			UUID productId,
			String sku,
			String productName,
			String movementType,
			BigDecimal deltaQuantity,
			BigDecimal beforeOnHand,
			BigDecimal afterOnHand,
			BigDecimal beforeReserved,
			BigDecimal afterReserved,
			String unitCode,
			int quantityScale,
			UUID voucherId,
			String voucherCode,
			String voucherType,
			String sourceName,
			String note,
			boolean isInitialStock,
			String reasonCode,
			String reasonDetail,
			UUID compensatesTransactionId,
			UUID compensatedByTransactionId,
			List<UUID> compensatedByTransactionIds,
			boolean canCompensate,
			UUID referenceId,
			String referenceType,
			UUID actorUserId,
			String sourceService,
			Instant createdAt) {
	}

	public record PagedLedgerView(
			List<LedgerEntryView> items,
			int page,
			int size,
			long totalElements,
			int totalPages) {
	}
}
