package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.port.out.BalanceStore;
import com.ragpos.inventory_service.application.port.out.BalanceStore.PositiveInitResult;
import com.ragpos.inventory_service.application.port.out.BalanceStore.ZeroBalanceResult;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Handles internal product initial balance initialization and positive initial stock voucher creation
 * (Plan 02 Task 3, FR-PROD06, P13-P14, D3-04, D3-05).
 * Product verification HTTP happens strictly OUTSIDE DB transactions.
 */
@Service
public class InitializeProductBalance {

	private final BalanceStore balanceStore;
	private final ProductCatalogClient productCatalog;

	public InitializeProductBalance(BalanceStore balanceStore, ProductCatalogClient productCatalog) {
		this.balanceStore = balanceStore;
		this.productCatalog = productCatalog;
	}

	public ZeroBalanceResult initializeZeroBalance(
			UUID tenantId,
			UUID productId,
			String rawRequestKey,
			String sourceService) {
		if (tenantId == null || productId == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "tenantId và productId là bắt buộc.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);

		ProductSummary product = productCatalog.getById(tenantId, productId)
				.orElseThrow(() -> InventoryException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm trong hộ kinh doanh."));

		String hash = CanonicalRequestHasher.hash(
				InventoryOperationType.INIT_ZERO_BALANCE,
				product.productId(),
				"init_zero_balance",
				Map.of("tenantId", tenantId, "productId", product.productId()));

		return balanceStore.initializeZeroBalance(
				tenantId, product.productId(), product.unitCode(), product.quantityScale(),
				requestKey, hash, sourceService);
	}

	public PositiveInitResult recordPositiveInitialStock(
			UUID tenantId,
			UUID productId,
			UUID actorUserId,
			BigDecimal quantity,
			String rawRequestKey,
			String sourceService) {
		if (tenantId == null || productId == null || actorUserId == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "tenantId, productId và actorUserId là bắt buộc.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);

		ProductSummary product = productCatalog.getById(tenantId, productId)
				.orElseThrow(() -> InventoryException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm trong hộ kinh doanh."));

		BigDecimal normalizedQty = InventoryRules.validatePositiveQuantity(
				quantity, product.quantityScale(), "quantity", "Số lượng tồn ban đầu");

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("tenantId", tenantId);
		payload.put("productId", product.productId());
		payload.put("quantity", normalizedQty);

		String hash = CanonicalRequestHasher.hash(
				InventoryOperationType.INITIAL_STOCK,
				product.productId(),
				"initial_stock",
				payload);

		return balanceStore.recordPositiveInitialStock(
				tenantId, product.productId(), actorUserId, normalizedQty,
				product.unitCode(), product.quantityScale(), requestKey, hash, sourceService);
	}
}
