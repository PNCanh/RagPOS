package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.adapter.out.persistence.NoOpActiveCountLockChecker;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.BalanceStore.BalanceRecord;
import com.ragpos.inventory_service.application.port.out.BalanceStore.ThresholdUpdateResult;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.query.QueryInventoryBalances;
import com.ragpos.inventory_service.application.query.QueryInventoryBalances.InventoryBalanceView;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Owner-only product threshold configuration (Plan 02 Task 7, FR-INV06, K15-K17, D4-10).
 * Allows non-negative thresholds matching product unit scale, 0 (disable alert), or NULL (unset).
 */
@Service
public class ManageThreshold {

	private final BalanceStore balanceStore;
	private final ProductCatalogClient productCatalog;
	private final ActiveCountLockChecker activeCountLocks;

	public ManageThreshold(BalanceStore balanceStore, ProductCatalogClient productCatalog) {
		this(balanceStore, productCatalog, new NoOpActiveCountLockChecker());
	}

	@Autowired
	public ManageThreshold(
			BalanceStore balanceStore,
			ProductCatalogClient productCatalog,
			ActiveCountLockChecker activeCountLocks) {
		this.balanceStore = balanceStore;
		this.productCatalog = productCatalog;
		this.activeCountLocks = activeCountLocks;
	}

	public InventoryBalanceView update(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			UUID productId,
			String rawRequestKey,
			BigDecimal minimumQuantity) {
		if (!isOwner) {
			throw InventoryException.forbidden("OWNER_ONLY", "Chỉ Chủ hộ mới có quyền cài đặt ngưỡng cảnh báo tồn kho.");
		}
		if (productId == null) {
			throw InventoryException.badRequest("PRODUCT_REQUIRED", "Mã sản phẩm là bắt buộc.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);

		ProductSummary product = productCatalog.getById(tenantId, productId)
				.orElseThrow(() -> InventoryException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm trong hộ kinh doanh."));

		BigDecimal normalizedMinimum = InventoryRules.validateOptionalNonNegativeMinimum(
				minimumQuantity, product.quantityScale());

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("productId", product.productId());
		payload.put("minimumQuantity", normalizedMinimum);

		String hash = CanonicalRequestHasher.hash(
				InventoryOperationType.UPDATE_THRESHOLD, product.productId(), "update_threshold", payload);

		ThresholdUpdateResult updated = balanceStore.updateThreshold(
				tenantId, product.productId(), product.unitCode(), product.quantityScale(),
				actorUserId, normalizedMinimum, requestKey, hash);
		boolean locked = activeCountLocks.isLockedForCount(tenantId, product.productId());
		BalanceRecord liveBalance = balanceStore.findByProductId(tenantId, product.productId())
				.orElseGet(() -> new BalanceRecord(
						tenantId,
						product.productId(),
						updated.onHandQuantity(),
						updated.reservedQuantity(),
						updated.availableQuantity(),
						updated.newMinimum(),
						updated.version(),
						updated.updatedAt()));
		return QueryInventoryBalances.toView(product, liveBalance, locked);
	}
}
