package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.VoucherStore;
import com.ragpos.inventory_service.application.port.out.VoucherStore.CompensatePersistenceCommand;
import com.ragpos.inventory_service.application.port.out.VoucherStore.CompensateResult;
import com.ragpos.inventory_service.application.port.out.VoucherStore.OriginalTransactionInfo;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Owner-only compensation for manual STOCK_IN / STOCK_OUT transactions
 * (Plan 02 Task 6, K10-K11, XN-DESIGN-02 max 1 successful compensation per original line).
 */
@Service
public class CompensateStockTransaction {

	private final VoucherStore voucherStore;
	private final ProductCatalogClient productCatalog;

	public CompensateStockTransaction(VoucherStore voucherStore, ProductCatalogClient productCatalog) {
		this.voucherStore = voucherStore;
		this.productCatalog = productCatalog;
	}

	public CompensateResult execute(Command cmd) {
		if (cmd == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu thông tin giao dịch bù.");
		}
		if (!cmd.isOwner()) {
			throw InventoryException.forbidden("OWNER_ONLY", "Chỉ Chủ hộ mới có quyền bù giao dịch nhập/xuất thủ công.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(cmd.requestKey());
		if (cmd.originalTransactionId() == null) {
			throw InventoryException.badRequest("TRANSACTION_ID_REQUIRED", "Mã giao dịch gốc là bắt buộc.");
		}

		// D4-06: Require meaningful non-blank compensation reason without silent default fallback.
		String reasonCode = cmd.reasonCode() == null ? "" : cmd.reasonCode().trim().toUpperCase();
		if (reasonCode.isEmpty()) {
			throw InventoryException.badRequest(
					"VALIDATION_ERROR", "Vui lòng chọn hoặc nhập mã lý do bù giao dịch.",
					Map.of("reasonCode", "Mã lý do bù không được để trống."));
		}
		if (reasonCode.length() > 40) {
			throw InventoryException.badRequest(
					"VALIDATION_ERROR", "Mã lý do bù tối đa 40 ký tự.",
					Map.of("reasonCode", "Tối đa 40 ký tự."));
		}
		String reasonDetail = cmd.reasonDetail() == null ? "" : cmd.reasonDetail().trim();
		if (reasonDetail.isEmpty()) {
			throw InventoryException.badRequest(
					"VALIDATION_ERROR", "Vui lòng nhập lý do chi tiết khi bù giao dịch kho.",
					Map.of("reasonDetail", "Lý do bù không được để trống."));
		}
		if (reasonDetail.length() > 500) {
			throw InventoryException.badRequest(
					"VALIDATION_ERROR", "Lý do chi tiết tối đa 500 ký tự.",
					Map.of("reasonDetail", "Tối đa 500 ký tự."));
		}

		OriginalTransactionInfo original = voucherStore.findTransactionForCompensation(cmd.tenantId(), cmd.originalTransactionId())
				.orElseThrow(() -> InventoryException.notFound("TRANSACTION_NOT_FOUND", "Không tìm thấy giao dịch gốc trong hộ kinh doanh."));

		if (original.initialStock()
				|| original.compensatedTransactionId() != null
				|| (!"STOCK_IN".equals(original.movementType()) && !"STOCK_OUT".equals(original.movementType()))) {
			throw InventoryException.badRequest(
					"TRANSACTION_NOT_COMPENSABLE",
					"Chỉ được bù giao dịch nhập hoặc xuất thủ công; không bù tồn ban đầu, xuất bán, nhận trả, kiểm kê hoặc giao dịch bù.");
		}

		// Fetch product scale strictly OUTSIDE DB TX
		ProductSummary product = productCatalog.getById(cmd.tenantId(), original.productId())
				.orElseThrow(() -> InventoryException.notFound("PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm liên kết giao dịch gốc."));

		BigDecimal normalizedQty = InventoryRules.validatePositiveQuantity(
				cmd.quantity(), product.quantityScale(), "quantity", "Số lượng bù");

		BigDecimal maxQty = original.deltaQuantity().abs();
		if (normalizedQty.compareTo(maxQty) > 0) {
			throw InventoryException.badRequest(
					"COMPENSATION_EXCEEDS_ORIGINAL",
					"Số lượng bù không được vượt quá trị tuyệt đối số lượng giao dịch gốc (" + maxQty.toPlainString() + ").",
					Map.of("quantity", "Số lượng bù tối đa là " + maxQty.toPlainString() + "."));
		}

		Map<String, Object> canonicalPayload = new LinkedHashMap<>();
		canonicalPayload.put("originalTransactionId", cmd.originalTransactionId());
		canonicalPayload.put("quantity", normalizedQty);
		canonicalPayload.put("reasonCode", reasonCode);
		canonicalPayload.put("reasonDetail", reasonDetail);

		String hash = CanonicalRequestHasher.hash(
				InventoryOperationType.COMPENSATE_STOCK, cmd.originalTransactionId(), "compensate", canonicalPayload);

		return voucherStore.compensateTransaction(new CompensatePersistenceCommand(
				cmd.tenantId(), cmd.actorUserId(), cmd.originalTransactionId(),
				requestKey, hash, normalizedQty, reasonCode, reasonDetail));
	}

	public record Command(
			UUID tenantId,
			UUID actorUserId,
			boolean isOwner,
			UUID originalTransactionId,
			String requestKey,
			BigDecimal quantity,
			String reasonCode,
			String reasonDetail) {
	}
}
