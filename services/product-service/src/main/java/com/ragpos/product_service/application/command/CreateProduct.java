package com.ragpos.product_service.application.command;

import com.ragpos.product_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.product_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.product_service.application.port.out.ProductStore;
import com.ragpos.product_service.application.port.out.ProductStore.CreatePersistenceCommand;
import com.ragpos.product_service.application.port.out.ProductStore.CreatePersistenceResult;
import com.ragpos.product_service.application.port.out.ProductStore.ProductView;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import com.ragpos.product_service.domain.model.UnitDefinition;
import com.ragpos.product_service.domain.service.ProductValidator;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Product creation use case (FR-PROD01..03, FR-PROD06, P01..P14).
 * Enforces split permissions (product.manage + inventory.stock_in for positive initial stock)
 * before persisting, commits local DB transaction first, then dispatches initial stock outside TX.
 */
@Service
public class CreateProduct {

	private static final String PERMISSION_PRODUCT_MANAGE = "product.manage";
	private static final String PERMISSION_INVENTORY_STOCK_IN = "inventory.stock_in";

	private final ProductStore productStore;
	private final InitialStockDispatcher initialStockDispatcher;

	public CreateProduct(ProductStore productStore, InitialStockDispatcher initialStockDispatcher) {
		this.productStore = productStore;
		this.initialStockDispatcher = initialStockDispatcher;
	}

	public ProductView execute(Command cmd) {
		Set<String> perms = cmd.permissions() == null ? Set.of() : cmd.permissions();
		if (!perms.contains(PERMISSION_PRODUCT_MANAGE)) {
			throw ProductException.forbidden("FORBIDDEN", "Không có quyền tạo sản phẩm.");
		}

		String requestKey = OperationRequestSupport.normalizeRequestKey(cmd.requestKey());
		String productName = ProductValidator.normalizeProductName(cmd.productName());
		String manualSku = ProductValidator.normalizeOptionalSku(cmd.sku()).orElse(null);
		String barcode = ProductValidator.normalizeOptionalBarcode(cmd.barcode()).orElse(null);
		UnitDefinition unit = UnitDefinition.fromCode(cmd.unitCode());
		BigDecimal sellingPrice = ProductValidator.validateSellingPriceVnd(cmd.sellingPrice());
		BigDecimal initialQuantity = ProductValidator.validateInitialStockQuantity(cmd.initialQuantity(), unit);

		boolean positiveInitialStock = initialQuantity.compareTo(BigDecimal.ZERO) > 0;
		if (positiveInitialStock && !perms.contains(PERMISSION_INVENTORY_STOCK_IN)) {
			throw ProductException.forbidden(
					"MISSING_STOCK_IN_PERMISSION",
					"Bạn không có quyền nhập kho để khai báo tồn ban đầu dương; hãy để trống hoặc nhập 0.");
		}

		InitialStockIntentType intentType = positiveInitialStock
				? InitialStockIntentType.POSITIVE_INITIAL_STOCK
				: InitialStockIntentType.ZERO_BALANCE_INIT;

		Map<String, Object> canonicalPayload = new LinkedHashMap<>();
		canonicalPayload.put("productName", productName);
		canonicalPayload.put("sku", manualSku);
		canonicalPayload.put("barcode", barcode);
		canonicalPayload.put("unitCode", unit.code());
		canonicalPayload.put("sellingPrice", sellingPrice);
		canonicalPayload.put("categoryId", cmd.categoryId());
		canonicalPayload.put("initialQuantity", initialQuantity);

		String requestHash = CanonicalRequestHasher.hash(
				ProductOperationType.CREATE_PRODUCT, null, "create", canonicalPayload);

		CreatePersistenceResult persisted = productStore.create(new CreatePersistenceCommand(
				cmd.tenantId(),
				cmd.actorUserId(),
				requestKey,
				requestHash,
				productName,
				manualSku,
				barcode,
				unit.code(),
				unit.quantityScale(),
				sellingPrice,
				cmd.categoryId(),
				intentType,
				initialQuantity));

		if (!persisted.newlyCreated()) {
			return persisted.product();
		}

		return initialStockDispatcher.tryDispatchAfterCreate(cmd.tenantId(), persisted.product().productId());
	}

	public record Command(
			UUID tenantId,
			UUID actorUserId,
			Set<String> permissions,
			String requestKey,
			String productName,
			String sku,
			String barcode,
			String unitCode,
			BigDecimal sellingPrice,
			UUID categoryId,
			BigDecimal initialQuantity) {
	}
}
