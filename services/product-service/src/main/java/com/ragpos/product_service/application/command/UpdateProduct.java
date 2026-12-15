package com.ragpos.product_service.application.command;

import com.ragpos.product_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.product_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.product_service.application.port.out.ProductStore;
import com.ragpos.product_service.application.port.out.ProductStore.ChangeStatusPersistenceCommand;
import com.ragpos.product_service.application.port.out.ProductStore.ProductView;
import com.ragpos.product_service.application.port.out.ProductStore.UpdatePersistenceCommand;
import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.ProductOperationType;
import com.ragpos.product_service.domain.model.ProductStatus;
import com.ragpos.product_service.domain.service.ProductValidator;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Product update and lifecycle use case (FR-PROD04, P04-P12, P15, V2-07, D2-07).
 */
@Service
public class UpdateProduct {

	private final ProductStore productStore;

	public UpdateProduct(ProductStore productStore) {
		this.productStore = productStore;
	}

	public ProductView update(UpdateCommand cmd) {
		if (cmd.expectedVersion() == null || cmd.expectedVersion() < 0) {
			throw ProductException.badRequest(
					"INVALID_VERSION",
					"expectedVersion là bắt buộc và phải >= 0.",
					Map.of("expectedVersion", "Thiếu phiên bản hiện tại của sản phẩm."));
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(cmd.requestKey());
		String productName = ProductValidator.normalizeProductName(cmd.productName());
		BigDecimal sellingPrice = ProductValidator.validateSellingPriceVnd(cmd.sellingPrice());
		String normalizedBarcode = cmd.updateBarcode()
				? ProductValidator.normalizeOptionalBarcode(cmd.barcode()).orElse(null)
				: null;

		// D2-07: Explicitly distinguish omitted field (keep) vs present-with-null (clear) in canonical hash.
		Map<String, Object> canonicalPayload = new LinkedHashMap<>();
		canonicalPayload.put("expectedVersion", cmd.expectedVersion());
		canonicalPayload.put("productName", productName);
		canonicalPayload.put("sellingPrice", sellingPrice);
		if (cmd.updateBarcode()) {
			canonicalPayload.put("barcode", normalizedBarcode);
		}
		if (cmd.updateCategory()) {
			canonicalPayload.put("categoryId", cmd.categoryId());
		}

		String requestHash = CanonicalRequestHasher.hash(
				ProductOperationType.UPDATE_PRODUCT, cmd.productId(), "update", canonicalPayload);

		return productStore.update(new UpdatePersistenceCommand(
				cmd.tenantId(),
				cmd.actorUserId(),
				cmd.productId(),
				cmd.expectedVersion(),
				requestKey,
				requestHash,
				productName,
				cmd.updateBarcode(),
				normalizedBarcode,
				cmd.updateCategory(),
				cmd.categoryId(),
				sellingPrice));
	}

	public ProductView changeStatus(
			UUID tenantId,
			UUID actorUserId,
			UUID productId,
			ProductStatus targetStatus,
			Long expectedVersion,
			String rawRequestKey) {
		if (expectedVersion == null || expectedVersion < 0) {
			throw ProductException.badRequest(
					"INVALID_VERSION",
					"expectedVersion là bắt buộc và phải >= 0.",
					Map.of("expectedVersion", "Thiếu phiên bản hiện tại của sản phẩm."));
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(rawRequestKey);
		String action = targetStatus == ProductStatus.DISCONTINUED ? "discontinue" : "reactivate";

		// V4-01: Distinct action ("discontinue" vs "reactivate") + targetResourceId in canonical hash.
		String requestHash = CanonicalRequestHasher.hash(
				ProductOperationType.CHANGE_PRODUCT_STATUS,
				productId,
				action,
				Map.of("expectedVersion", expectedVersion));

		return productStore.changeStatus(new ChangeStatusPersistenceCommand(
				tenantId,
				actorUserId,
				productId,
				targetStatus,
				expectedVersion,
				requestKey,
				requestHash));
	}

	public record UpdateCommand(
			UUID tenantId,
			UUID actorUserId,
			UUID productId,
			Long expectedVersion,
			String requestKey,
			String productName,
			boolean updateBarcode,
			String barcode,
			boolean updateCategory,
			UUID categoryId,
			BigDecimal sellingPrice) {
	}
}
