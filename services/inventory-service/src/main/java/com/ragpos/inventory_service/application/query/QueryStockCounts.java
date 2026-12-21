package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore.AdjustmentFilter;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore.AdjustmentRow;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore.CountSessionRow;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore.PagedAdjustmentsResult;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore.PagedSessionsResult;
import com.ragpos.inventory_service.application.port.out.StockCountQueryStore.SessionFilter;
import com.ragpos.inventory_service.application.port.out.StockCountStore;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSessionView;
import com.ragpos.inventory_service.domain.model.AdjustmentStatus;
import com.ragpos.inventory_service.domain.model.CountSessionStatus;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.service.StockCountPolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * RBAC-isolated stock count session & adjustment request queries (Plan 04 Task 6: SC08, SC09, SC12, SC16, SC17).
 */
@Service
public class QueryStockCounts {

	private static final String PERMISSION_COUNT = "inventory.count";
	private static final String PERMISSION_HISTORY_READ = "inventory.history.read";
	private static final String PERMISSION_APPROVE = "inventory.adjust.approve";

	private final StockCountStore stockCountStore;
	private final StockCountQueryStore queryStore;
	private final ProductCatalogClient productCatalog;
	private final Clock clock;

	@Autowired
	public QueryStockCounts(
			StockCountStore stockCountStore,
			StockCountQueryStore queryStore,
			ProductCatalogClient productCatalog,
			ObjectProvider<Clock> clockProvider) {
		this(stockCountStore, queryStore, productCatalog, clockProvider.getIfAvailable(Clock::systemUTC));
	}

	public QueryStockCounts(
			StockCountStore stockCountStore,
			StockCountQueryStore queryStore,
			ProductCatalogClient productCatalog,
			Clock clock) {
		this.stockCountStore = stockCountStore;
		this.queryStore = queryStore;
		this.productCatalog = productCatalog;
		this.clock = clock;
	}

	public ActiveSessionResponse getActiveSession(UUID tenantId, UUID actorUserId, Set<String> permissions) {
		requireAuth(tenantId, actorUserId);
		if (permissions == null || !permissions.contains(PERMISSION_COUNT)) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền thực hiện kiểm kê tồn kho.");
		}
		CountSessionView session = stockCountStore.findActiveSessionForActor(tenantId, actorUserId).orElse(null);
		return new ActiveSessionResponse(session, clock.instant());
	}

	public PagedSessionsView listSessions(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions,
			UUID productId,
			String rawStatus,
			int page,
			int size) {
		requireAuth(tenantId, actorUserId);
		requireSessionHistoryPermission(permissions);
		String status = normalizeSessionStatus(rawStatus);
		UUID scopedCountedBy = isOwner ? null : actorUserId;

		PagedSessionsResult result = queryStore.searchSessions(
				new SessionFilter(tenantId, scopedCountedBy, productId, status, page, size));
		List<UUID> productIds = result.items().stream().map(CountSessionRow::productId).distinct().toList();
		Map<UUID, ProductSummary> catalog = productIds.isEmpty()
				? Map.of()
				: productCatalog.findByIds(tenantId, productIds);

		List<CountSessionHistoryView> views = result.items().stream()
				.map(row -> toSessionView(row, catalog.get(row.productId())))
				.toList();
		return new PagedSessionsView(views, result.page(), result.size(), result.totalElements(), result.totalPages());
	}

	public CountSessionHistoryView getSessionDetail(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions,
			UUID sessionId) {
		requireAuth(tenantId, actorUserId);
		requireSessionHistoryPermission(permissions);
		if (sessionId == null) {
			throw InventoryException.badRequest("SESSION_REQUIRED", "Mã phiên kiểm kê là bắt buộc.");
		}
		CountSessionRow row = queryStore.findSessionById(tenantId, sessionId)
				.orElseThrow(() -> InventoryException.notFound("COUNT_SESSION_NOT_FOUND", "Không tìm thấy phiên kiểm kê."));
		if (!isOwner && !row.countedBy().equals(actorUserId)) {
			throw InventoryException.forbidden("FORBIDDEN", "Bạn chỉ được xem phiên kiểm kê do chính mình mở.");
		}
		ProductSummary product = productCatalog.getById(tenantId, row.productId()).orElse(null);
		return toSessionView(row, product);
	}

	public PagedAdjustmentsView listAdjustments(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions,
			String rawStatus,
			UUID productId,
			int page,
			int size) {
		requireAuth(tenantId, actorUserId);
		requireAdjustmentViewPermission(permissions);
		String status = normalizeAdjustmentStatus(rawStatus);
		UUID scopedRequestedBy = isOwner ? null : actorUserId;

		PagedAdjustmentsResult result = queryStore.searchAdjustments(
				new AdjustmentFilter(tenantId, scopedRequestedBy, status, productId, page, size));
		List<UUID> productIds = result.items().stream().map(AdjustmentRow::productId).distinct().toList();
		Map<UUID, ProductSummary> catalog = productIds.isEmpty()
				? Map.of()
				: productCatalog.findByIds(tenantId, productIds);

		Instant now = clock.instant();
		List<AdjustmentHistoryView> views = result.items().stream()
				.map(row -> toAdjustmentView(row, catalog.get(row.productId()), actorUserId, isOwner, permissions, now))
				.toList();
		return new PagedAdjustmentsView(views, result.page(), result.size(), result.totalElements(), result.totalPages());
	}

	public AdjustmentHistoryView getAdjustmentDetail(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions,
			UUID adjustmentId) {
		requireAuth(tenantId, actorUserId);
		requireAdjustmentViewPermission(permissions);
		if (adjustmentId == null) {
			throw InventoryException.badRequest("ADJUSTMENT_REQUIRED", "Mã yêu cầu điều chỉnh là bắt buộc.");
		}
		AdjustmentRow row = queryStore.findAdjustmentById(tenantId, adjustmentId)
				.orElseThrow(() -> InventoryException.notFound("ADJUSTMENT_NOT_FOUND", "Không tìm thấy yêu cầu điều chỉnh tồn kho."));
		if (!isOwner && !row.requestedBy().equals(actorUserId)) {
			throw InventoryException.forbidden("FORBIDDEN", "Bạn chỉ được xem yêu cầu điều chỉnh do chính mình tạo.");
		}
		ProductSummary product = productCatalog.getById(tenantId, row.productId()).orElse(null);
		return toAdjustmentView(row, product, actorUserId, isOwner, permissions, clock.instant());
	}

	private static CountSessionHistoryView toSessionView(CountSessionRow r, ProductSummary product) {
		boolean completed = "COMPLETED".equals(r.status());
		return new CountSessionHistoryView(
				r.sessionId(),
				r.productId(),
				product == null ? null : product.sku(),
				product == null ? null : product.productName(),
				product == null ? null : product.unitCode(),
				product == null ? null : product.quantityScale(),
				r.status(),
				r.openedAt(),
				r.expiresAt(),
				r.extensionCount(),
				r.maxExtensions(),
				r.countedBy(),
				r.recountOfAdjustmentId(),
				r.recountOfCountId(),
				r.sourceIncidentId(),
				r.closedAt(),
				r.closedReason(),
				r.closedBy(),
				completed ? r.countId() : null,
				completed ? r.systemQuantity() : null,
				completed ? r.actualQuantity() : null,
				completed ? r.deltaQuantity() : null,
				completed ? r.reasonCode() : null,
				completed ? r.note() : null,
				completed ? r.countedAt() : null,
				completed ? r.adjustmentId() : null,
				completed ? r.adjustmentStatus() : null);
	}

	private static AdjustmentHistoryView toAdjustmentView(
			AdjustmentRow r,
			ProductSummary product,
			UUID actorUserId,
			boolean isOwner,
			Set<String> permissions,
			Instant now) {
		boolean pending = "PENDING".equals(r.status());
		boolean isOverdue = pending && StockCountPolicy.isOverduePending(r.createdAt(), now);
		long pendingHours = pending ? Math.max(0L, Duration.between(r.createdAt(), now).toHours()) : 0L;
		BigDecimal currentOnHand = r.currentOnHand();
		BigDecimal currentReserved = r.currentReserved();
		BigDecimal projectedOnHand = currentOnHand == null ? null : currentOnHand.add(r.deltaQuantity());
		boolean canApprove = isOwner
				&& permissions != null
				&& permissions.contains(PERMISSION_APPROVE)
				&& pending
				&& !r.requestedBy().equals(actorUserId);
		boolean canWithdraw = pending
				&& permissions != null
				&& permissions.contains(PERMISSION_COUNT)
				&& r.requestedBy().equals(actorUserId);

		return new AdjustmentHistoryView(
				r.adjustmentId(),
				r.countId(),
				r.sessionId(),
				r.productId(),
				product == null ? null : product.sku(),
				product == null ? null : product.productName(),
				product == null ? null : product.unitCode(),
				product == null ? null : product.quantityScale(),
				r.status(),
				r.requestedBy(),
				r.decidedBy(),
				r.decisionReason(),
				r.withdrawReason(),
				r.approvedLedgerTxId(),
				r.decidedAt(),
				r.withdrawnAt(),
				r.createdAt(),
				isOverdue,
				pendingHours,
				r.systemQuantity(),
				r.actualQuantity(),
				r.deltaQuantity(),
				r.reasonCode(),
				r.note(),
				r.countedAt(),
				r.recountOfAdjustmentId(),
				r.recountOfCountId(),
				r.sourceIncidentId(),
				currentOnHand,
				currentReserved,
				projectedOnHand,
				canApprove,
				canWithdraw);
	}

	private static void requireAuth(UUID tenantId, UUID actorUserId) {
		if (tenantId == null || actorUserId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người dùng hoặc hộ kinh doanh.");
		}
	}

	private static void requireSessionHistoryPermission(Set<String> permissions) {
		if (permissions == null
				|| (!permissions.contains(PERMISSION_HISTORY_READ) && !permissions.contains(PERMISSION_COUNT))) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền xem lịch sử phiên kiểm kê.");
		}
	}

	private static void requireAdjustmentViewPermission(Set<String> permissions) {
		if (permissions == null
				|| (!permissions.contains(PERMISSION_HISTORY_READ) && !permissions.contains(PERMISSION_APPROVE))) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền xem yêu cầu điều chỉnh tồn kho.");
		}
	}

	private static String normalizeSessionStatus(String raw) {
		if (raw == null || raw.trim().isEmpty()) {
			return null;
		}
		String upper = raw.trim().toUpperCase(Locale.ROOT);
		try {
			return CountSessionStatus.valueOf(upper).name();
		} catch (IllegalArgumentException ex) {
			throw InventoryException.badRequest(
					"INVALID_SESSION_STATUS",
					"Trạng thái phiên kiểm kê không hợp lệ.",
					Map.of("status", "Trạng thái hợp lệ gồm OPEN, COMPLETED, CANCELLED, EXPIRED."));
		}
	}

	private static String normalizeAdjustmentStatus(String raw) {
		if (raw == null || raw.trim().isEmpty()) {
			return null;
		}
		String upper = raw.trim().toUpperCase(Locale.ROOT);
		try {
			return AdjustmentStatus.valueOf(upper).name();
		} catch (IllegalArgumentException ex) {
			throw InventoryException.badRequest(
					"INVALID_ADJUSTMENT_STATUS",
					"Trạng thái yêu cầu điều chỉnh không hợp lệ.",
					Map.of("status", "Trạng thái hợp lệ gồm PENDING, APPROVED, REJECTED, WITHDRAWN."));
		}
	}

	public record ActiveSessionResponse(CountSessionView activeSession, Instant serverNow) {
		public ActiveSessionResponse(CountSessionView activeSession) {
			this(activeSession, null);
		}
	}

	public record PagedSessionsView(
			List<CountSessionHistoryView> items,
			int page,
			int size,
			long totalElements,
			int totalPages) {
	}

	public record CountSessionHistoryView(
			UUID sessionId,
			UUID productId,
			String sku,
			String productName,
			String unitCode,
			Integer quantityScale,
			String status,
			Instant openedAt,
			Instant expiresAt,
			int extensionCount,
			int maxExtensions,
			UUID countedBy,
			UUID recountOfAdjustmentId,
			UUID recountOfCountId,
			UUID sourceIncidentId,
			Instant closedAt,
			String closedReason,
			UUID closedBy,
			UUID countId,
			BigDecimal systemQuantity,
			BigDecimal actualQuantity,
			BigDecimal deltaQuantity,
			String reasonCode,
			String note,
			Instant countedAt,
			UUID adjustmentId,
			String adjustmentStatus) {
	}

	public record PagedAdjustmentsView(
			List<AdjustmentHistoryView> items,
			int page,
			int size,
			long totalElements,
			int totalPages) {
	}

	public record AdjustmentHistoryView(
			UUID adjustmentId,
			UUID countId,
			UUID sessionId,
			UUID productId,
			String sku,
			String productName,
			String unitCode,
			Integer quantityScale,
			String status,
			UUID requestedBy,
			UUID decidedBy,
			String decisionReason,
			String withdrawReason,
			UUID approvedLedgerTxId,
			Instant decidedAt,
			Instant withdrawnAt,
			Instant createdAt,
			boolean isOverdue,
			long pendingHours,
			BigDecimal systemQuantity,
			BigDecimal actualQuantity,
			BigDecimal deltaQuantity,
			String reasonCode,
			String note,
			Instant countedAt,
			UUID recountOfAdjustmentId,
			UUID recountOfCountId,
			UUID sourceIncidentId,
			BigDecimal currentOnHand,
			BigDecimal currentReserved,
			BigDecimal projectedOnHand,
			boolean canApprove,
			boolean canWithdraw) {
	}
}
