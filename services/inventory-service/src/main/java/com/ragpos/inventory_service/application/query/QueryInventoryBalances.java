package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.BalanceStore.BalanceRecord;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.StockStatus;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Joins Product Service metadata with Inventory balances per K12-K17 without storing product data copies
 * or fabricating zero balances on outage.
 */
@Service
public class QueryInventoryBalances {

	private final ProductCatalogClient productCatalog;
	private final BalanceStore balanceStore;
	private final ActiveCountLockChecker activeCountLocks;
	private final Clock clock;

	@Autowired
	public QueryInventoryBalances(
			ProductCatalogClient productCatalog,
			BalanceStore balanceStore,
			ActiveCountLockChecker activeCountLocks,
			org.springframework.beans.factory.ObjectProvider<Clock> clockProvider) {
		this(productCatalog, balanceStore, activeCountLocks, clockProvider.getIfAvailable(Clock::systemUTC));
	}

	public QueryInventoryBalances(
			ProductCatalogClient productCatalog,
			BalanceStore balanceStore,
			ActiveCountLockChecker activeCountLocks,
			Clock clock) {
		this.productCatalog = productCatalog;
		this.balanceStore = balanceStore;
		this.activeCountLocks = activeCountLocks;
		this.clock = clock;
	}

	public BalanceListResponse list(
			UUID tenantId,
			String query,
			Boolean underThreshold,
			boolean includeZeroDiscontinued) {
		return list(tenantId, query, underThreshold, includeZeroDiscontinued, 0, 20);
	}

	public BalanceListResponse list(
			UUID tenantId,
			String query,
			Boolean underThreshold,
			boolean includeZeroDiscontinued,
			int page,
			int size) {
		int safePage = Math.max(0, page);
		int safeSize = size <= 0 ? 20 : Math.min(size, 100);
		boolean hasSearch = query != null && !query.trim().isEmpty();
		List<ProductSummary> rawProducts = productCatalog.searchAllForInventory(tenantId, query, true);
		if (rawProducts.isEmpty()) {
			return new BalanceListResponse(List.of(), safePage, safeSize, 0L, 0, clock.instant());
		}

		// Stable deterministic sort across full catalog before filtering & pagination (D4-02)
		List<ProductSummary> products = rawProducts.stream()
				.sorted(java.util.Comparator
						.comparing(ProductSummary::productName, String.CASE_INSENSITIVE_ORDER)
						.thenComparing(ProductSummary::sku, String.CASE_INSENSITIVE_ORDER)
						.thenComparing(ProductSummary::productId))
				.toList();

		List<UUID> allProductIds = products.stream().map(ProductSummary::productId).toList();
		Map<UUID, BalanceRecord> balances = new java.util.LinkedHashMap<>();
		Set<UUID> countingIds = new java.util.HashSet<>();
		Set<UUID> pendingNegAdjIds = new java.util.HashSet<>();
		// Batch in chunks of 500 for DB IN (...) hygiene without N+1 calls
		for (int from = 0; from < allProductIds.size(); from += 500) {
			List<UUID> chunk = allProductIds.subList(from, Math.min(allProductIds.size(), from + 500));
			balances.putAll(balanceStore.findByProductIds(tenantId, chunk));
			countingIds.addAll(activeCountLocks.findActiveCountProductIds(tenantId, chunk));
			pendingNegAdjIds.addAll(balanceStore.findPendingNegativeAdjustmentProductIds(tenantId, chunk));
		}

		List<InventoryBalanceView> filtered = new ArrayList<>();
		for (ProductSummary product : products) {
			BalanceRecord bal = balances.get(product.productId());
			boolean isDiscontinued = product.isDiscontinued();
			boolean hasPositiveOnHand = bal != null && bal.onHandQuantity().compareTo(BigDecimal.ZERO) > 0;

			// K12: Default list shows ACTIVE products + DISCONTINUED products with S > 0.
			// Explicit search or includeZeroDiscontinued also surfaces DISCONTINUED products with S = 0.
			if (isDiscontinued && !hasPositiveOnHand && !hasSearch && !includeZeroDiscontinued) {
				continue;
			}

			if (Boolean.TRUE.equals(underThreshold)) {
				if (bal == null || !InventoryRules.isBelowThresholdForFilter(
						bal.onHandQuantity(), bal.reservedQuantity(), bal.minimumQuantity())) {
					continue;
				}
			}

			filtered.add(toView(
					product,
					bal,
					countingIds.contains(product.productId()),
					pendingNegAdjIds.contains(product.productId())));
		}

		long totalElements = filtered.size();
		int totalPages = totalElements == 0 ? 0 : (int) ((totalElements + safeSize - 1) / safeSize);
		int startIdx = safePage * safeSize;
		List<InventoryBalanceView> pageItems = startIdx >= filtered.size()
				? List.of()
				: List.copyOf(filtered.subList(startIdx, Math.min(filtered.size(), startIdx + safeSize)));

		return new BalanceListResponse(pageItems, safePage, safeSize, totalElements, totalPages, clock.instant());
	}

	public InventoryBalanceView getDetail(UUID tenantId, UUID productId) {
		ProductSummary product = productCatalog.getById(tenantId, productId)
				.orElseThrow(() -> InventoryException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm trong hộ kinh doanh."));
		BalanceRecord bal = balanceStore.findByProductId(tenantId, productId).orElse(null);
		boolean locked = activeCountLocks.isLockedForCount(tenantId, productId);
		boolean pendingNeg = balanceStore.findPendingNegativeAdjustmentProductIds(tenantId, List.of(productId)).contains(productId);
		return toView(product, bal, locked, pendingNeg);
	}

	public InventoryBalanceView scanByBarcode(UUID tenantId, String barcode) {
		if (barcode == null || barcode.trim().isEmpty()) {
			throw InventoryException.badRequest(
					"BARCODE_REQUIRED", "Vui lòng nhập hoặc quét mã vạch.",
					Map.of("barcode", "Mã vạch không được để trống."));
		}
		ProductSummary product = productCatalog.findByBarcode(tenantId, barcode.trim(), true)
				.orElseThrow(() -> InventoryException.notFound("BARCODE_NOT_FOUND", "Không tìm thấy sản phẩm với mã vạch này."));
		BalanceRecord bal = balanceStore.findByProductId(tenantId, product.productId()).orElse(null);
		boolean locked = activeCountLocks.isLockedForCount(tenantId, product.productId());
		boolean pendingNeg = balanceStore.findPendingNegativeAdjustmentProductIds(tenantId, List.of(product.productId()))
				.contains(product.productId());
		return toView(product, bal, locked, pendingNeg);
	}

	public static InventoryBalanceView toView(ProductSummary p, BalanceRecord bal, boolean activeCountLocked) {
		return toView(p, bal, activeCountLocked, false);
	}

	public static InventoryBalanceView toView(
			ProductSummary p,
			BalanceRecord bal,
			boolean activeCountLocked,
			boolean hasPendingNegativeAdjustment) {
		boolean initialized = bal != null;
		StockStatus stockStatus = bal == null
				? null
				: InventoryRules.computeStatus(bal.onHandQuantity(), bal.reservedQuantity(), bal.minimumQuantity());
		boolean isUnderThreshold = bal != null && InventoryRules.isBelowThresholdForFilter(
				bal.onHandQuantity(), bal.reservedQuantity(), bal.minimumQuantity());
		return new InventoryBalanceView(
				p.productId(),
				p.sku(),
				p.barcode(),
				p.productName(),
				p.unitCode(),
				p.quantityScale(),
				p.status(),
				initialized,
				bal == null ? null : bal.onHandQuantity(),
				bal == null ? null : bal.reservedQuantity(),
				bal == null ? null : bal.availableQuantity(),
				bal == null ? null : bal.minimumQuantity(),
				stockStatus,
				isUnderThreshold,
				bal == null ? null : bal.version(),
				bal == null ? null : bal.updatedAt(),
				activeCountLocked,
				hasPendingNegativeAdjustment);
	}

	public record BalanceListResponse(
			List<InventoryBalanceView> items,
			int page,
			int size,
			long totalElements,
			int totalPages,
			Instant fetchedAt) {
	}

	public record InventoryBalanceView(
			UUID productId,
			String sku,
			String barcode,
			String productName,
			String unitCode,
			int quantityScale,
			String productStatus,
			boolean balanceInitialized,
			BigDecimal onHandQuantity,
			BigDecimal reservedQuantity,
			BigDecimal availableQuantity,
			BigDecimal minimumQuantity,
			StockStatus stockStatus,
			boolean isUnderThreshold,
			Long balanceVersion,
			Instant updatedAt,
			boolean activeCountLocked,
			boolean hasPendingNegativeAdjustment) {

		public InventoryBalanceView(
				UUID productId,
				String sku,
				String barcode,
				String productName,
				String unitCode,
				int quantityScale,
				String productStatus,
				boolean balanceInitialized,
				BigDecimal onHandQuantity,
				BigDecimal reservedQuantity,
				BigDecimal availableQuantity,
				BigDecimal minimumQuantity,
				StockStatus stockStatus,
				boolean isUnderThreshold,
				Long balanceVersion,
				Instant updatedAt,
				boolean activeCountLocked) {
			this(
					productId, sku, barcode, productName, unitCode, quantityScale, productStatus,
					balanceInitialized, onHandQuantity, reservedQuantity, availableQuantity, minimumQuantity,
					stockStatus, isUnderThreshold, balanceVersion, updatedAt, activeCountLocked, false);
		}
	}
}
