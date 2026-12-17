package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.OrderReservationLookupView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ProductReservationsView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReconciliationQueuePage;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationHistoryItem;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationHistoryPage;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only query service for Phase 3 reservation breakdown (`R18`), reservation history (`K18`),
 * reconciliation queue (`R16`), and order reservation lookup (`G3`).
 */
@Service
public class QueryReservations {

	private static final String PERMISSION_INVENTORY_READ = "inventory.read";
	private static final String PERMISSION_HISTORY_READ = "inventory.history.read";

	private final ReservationStore store;
	private final ProductCatalogClient catalog;
	private final Clock clock;

	@Autowired
	public QueryReservations(ReservationStore store, ProductCatalogClient catalog, Clock clock) {
		this.store = store;
		this.catalog = catalog;
		this.clock = clock;
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ProductReservationsView getActiveProductReservations(
			UUID tenantId, UUID productId, Set<String> permissions) {
		requirePermission(permissions, PERMISSION_INVENTORY_READ, "Không có quyền xem chi tiết giữ hàng (inventory.read).");
		if (productId == null) {
			throw InventoryException.badRequest("PRODUCT_REQUIRED", "Thiếu mã sản phẩm.");
		}
		return store.findActiveProductReservations(tenantId, productId, clock.instant());
	}

	public ReservationHistoryPage searchReservationHistory(
			UUID tenantId,
			Set<String> permissions,
			Instant from,
			Instant to,
			UUID productId,
			UUID orderId,
			String action,
			int page,
			int size) {
		requirePermission(permissions, PERMISSION_HISTORY_READ, "Không có quyền xem lịch sử giữ hàng (inventory.history.read).");
		ReservationHistoryPage raw = store.findReservationHistory(tenantId, from, to, productId, orderId, action, page, size);
		List<UUID> pids = raw.items().stream().map(ReservationHistoryItem::productId).filter(Objects::nonNull).distinct().toList();
		Map<UUID, ProductSummary> summaryMap = Map.of();
		if (!pids.isEmpty()) {
			try {
				summaryMap = catalog.findByIds(tenantId, pids);
			} catch (RuntimeException ignored) {
				summaryMap = Map.of();
			}
		}
		Map<UUID, ProductSummary> finalMap = summaryMap;
		List<ReservationHistoryItem> enriched = raw.items().stream()
				.map(item -> {
					ProductSummary p = finalMap.get(item.productId());
					if (p == null) {
						return item;
					}
					return new ReservationHistoryItem(
							item.historyId(),
							item.reservationId(),
							item.orderId(),
							item.productId(),
							p.sku(),
							p.productName(),
							item.unitCode() != null ? item.unitCode() : p.unitCode(),
							item.quantityScale() != null ? item.quantityScale() : p.quantityScale(),
							item.action(),
							item.quantityDelta(),
							item.reservedBefore(),
							item.reservedAfter(),
							item.actorUserId(),
							item.sourceService(),
							item.reason(),
							item.occurredAt());
				})
				.toList();
		return new ReservationHistoryPage(enriched, raw.page(), raw.size(), raw.totalElements(), raw.totalPages());
	}

	public ReconciliationQueuePage getReconciliations(UUID tenantId, boolean isOwner, int page, int size) {
		if (!isOwner) {
			throw InventoryException.forbidden("FORBIDDEN", "Chỉ Chủ hộ mới được phép xem hàng đợi đối soát giữ hàng.");
		}
		return store.findReconciliations(tenantId, page, size);
	}

	public OrderReservationLookupView findByOrderId(UUID tenantId, UUID orderId) {
		if (tenantId == null || orderId == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu mã hộ kinh doanh hoặc mã đơn hàng.");
		}
		return store.findByOrderId(tenantId, orderId)
				.orElseThrow(() -> InventoryException.notFound(
						"RESERVATION_NOT_FOUND", "Không tìm thấy giữ chỗ cho đơn hàng này."));
	}

	private static void requirePermission(Set<String> perms, String required, String message) {
		if (perms == null || !perms.contains(required)) {
			throw InventoryException.forbidden("FORBIDDEN", message);
		}
	}
}
