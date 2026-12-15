package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.ReturnIncidentLinkPort;
import com.ragpos.inventory_service.application.port.out.StockCountStore;
import com.ragpos.inventory_service.application.port.out.StockCountStore.CountSessionView;
import com.ragpos.inventory_service.application.port.out.StockCountStore.OpenPersistenceCommand;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Opens a blind single-product stock-count session (Plan 04 Task 2: SC01, SC04, SC08, SC10, SC11, F12).
 */
@Service
public class OpenCountSession {

	private static final String PERMISSION_COUNT = "inventory.count";

	private final StockCountStore store;
	private final ProductCatalogClient productCatalog;
	private final ReturnIncidentLinkPort returnIncidents;
	private final Clock clock;

	@org.springframework.beans.factory.annotation.Autowired
	public OpenCountSession(
			StockCountStore store,
			ProductCatalogClient productCatalog,
			ReturnIncidentLinkPort returnIncidents,
			org.springframework.beans.factory.ObjectProvider<Clock> clockProvider) {
		this(store, productCatalog, returnIncidents, clockProvider.getIfAvailable(Clock::systemUTC));
	}

	public OpenCountSession(
			StockCountStore store,
			ProductCatalogClient productCatalog,
			ReturnIncidentLinkPort returnIncidents,
			Clock clock) {
		this.store = store;
		this.productCatalog = productCatalog;
		this.returnIncidents = returnIncidents;
		this.clock = clock;
	}

	public CountSessionView open(
			UUID tenantId,
			UUID actorUserId,
			Set<String> permissions,
			UUID productId,
			String rawRequestKey,
			UUID recountOfAdjustmentId,
			UUID sourceIncidentId) {
		if (tenantId == null || actorUserId == null) {
			throw InventoryException.unauthorized("UNAUTHORIZED", "Thiếu thông tin người dùng hoặc hộ kinh doanh.");
		}
		if (permissions == null || !permissions.contains(PERMISSION_COUNT)) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền thực hiện kiểm kê tồn kho.");
		}
		if (productId == null) {
			throw InventoryException.badRequest(
					"PRODUCT_REQUIRED", "Mã sản phẩm là bắt buộc.", Map.of("productId", "Vui lòng chọn sản phẩm cần kiểm kê."));
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);

		ProductSummary product = productCatalog.getById(tenantId, productId)
				.orElseThrow(() -> InventoryException.notFound(
						"PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm trong hộ kinh doanh."));
		if (product.unitCode() == null || product.unitCode().isBlank()
				|| product.quantityScale() < 0 || product.quantityScale() > 3) {
			throw InventoryException.badRequest(
					"INVALID_PRODUCT_METADATA", "Thông tin đơn vị tính của sản phẩm không hợp lệ.");
		}

		if (sourceIncidentId != null) {
			returnIncidents.validateIncidentForProduct(tenantId, sourceIncidentId, productId);
		}

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("productId", productId);
		payload.put("recountOfAdjustmentId", recountOfAdjustmentId);
		payload.put("sourceIncidentId", sourceIncidentId);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.OPEN_COUNT_SESSION, productId, "open_count_session", payload);

		Instant now = clock.instant();
		// Commit any overdue sessions first in an independent transaction so failed opens never mask expiry (F13)
		store.expireOverdueForProductOrActor(tenantId, productId, actorUserId, now);

		return store.openSession(new OpenPersistenceCommand(
				tenantId, actorUserId, productId, requestKey, requestHash,
				recountOfAdjustmentId, sourceIncidentId, now));
	}
}
