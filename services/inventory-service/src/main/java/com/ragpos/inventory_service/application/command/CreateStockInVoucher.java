package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.VoucherStore;
import com.ragpos.inventory_service.application.port.out.VoucherStore.StockInPersistenceCommand;
import com.ragpos.inventory_service.application.port.out.VoucherStore.ValidatedVoucherLine;
import com.ragpos.inventory_service.application.port.out.VoucherStore.VoucherResult;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryException.LineError;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.model.StockInReason;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Multi-line manual Stock-In Voucher creation (Plan 02 Task 4, FR-INV02, K01-K05).
 * Resolves Product metadata strictly OUTSIDE DB transactions and enforces sorted line locking.
 */
@Service
public class CreateStockInVoucher {

	private final VoucherStore voucherStore;
	private final ProductCatalogClient productCatalog;

	public CreateStockInVoucher(VoucherStore voucherStore, ProductCatalogClient productCatalog) {
		this.voucherStore = voucherStore;
		this.productCatalog = productCatalog;
	}

	public VoucherResult execute(Command cmd) {
		if (cmd == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu thông tin phiếu nhập.");
		}
		String requestKey = OperationRequestSupport.normalizeRequestKey(cmd.requestKey());
		StockInReason reason = StockInReason.parseForManualVoucher(cmd.reasonCode());
		String reasonDetail = InventoryRules.validateRequiredReasonDetailIfOther(
				reason == StockInReason.OTHER, cmd.reasonDetail(), "reasonDetail");
		String sourceName = InventoryRules.normalizeOptionalBounded(cmd.sourceName(), 200, "sourceName", "Nguồn nhập");
		String note = InventoryRules.normalizeOptionalBounded(cmd.note(), 1000, "note", "Ghi chú");

		if (cmd.lines() == null || cmd.lines().isEmpty()) {
			throw InventoryException.badRequest(
					"EMPTY_VOUCHER_LINES", "Phiếu nhập kho phải có ít nhất một dòng sản phẩm.",
					Map.of("lines", "Danh sách sản phẩm không được rỗng."));
		}

		Set<UUID> seenProducts = new HashSet<>();
		List<UUID> productIds = new ArrayList<>(cmd.lines().size());
		List<LineError> structuralErrors = new ArrayList<>();
		for (int i = 0; i < cmd.lines().size(); i++) {
			LineInput line = cmd.lines().get(i);
			if (line == null || line.productId() == null) {
				structuralErrors.add(new LineError(i, null, "PRODUCT_REQUIRED", "Thiếu mã sản phẩm ở dòng " + (i + 1) + ".", null));
				continue;
			}
			if (!seenProducts.add(line.productId())) {
				structuralErrors.add(new LineError(i, line.productId(), "DUPLICATE_VOUCHER_PRODUCT",
						"Mỗi sản phẩm chỉ được xuất hiện tối đa một dòng trên phiếu.", null));
				continue;
			}
			productIds.add(line.productId());
		}
		if (!structuralErrors.isEmpty()) {
			throw InventoryException.badRequest(
					"VOUCHER_VALIDATION_FAILED", "Dữ liệu các dòng trên phiếu nhập không hợp lệ.");
		}

		// Product lookup strictly OUTSIDE DB TX
		Map<UUID, ProductSummary> catalog = productCatalog.findByIds(cmd.tenantId(), productIds);

		List<ValidatedVoucherLine> validatedLines = new ArrayList<>(cmd.lines().size());
		List<LineError> lineErrors = new ArrayList<>();
		for (int i = 0; i < cmd.lines().size(); i++) {
			LineInput line = cmd.lines().get(i);
			ProductSummary product = catalog.get(line.productId());
			if (product == null) {
				lineErrors.add(new LineError(i, line.productId(), "PRODUCT_NOT_FOUND",
						"Không tìm thấy sản phẩm trong hộ kinh doanh.", null));
				continue;
			}
			try {
				BigDecimal normalizedQty = InventoryRules.validatePositiveQuantity(
						line.quantity(), product.quantityScale(), "quantity", "Số lượng nhập");
				validatedLines.add(new ValidatedVoucherLine(
						i, product.productId(), product.productName(), product.sku(),
						product.unitCode(), product.quantityScale(), normalizedQty));
			} catch (InventoryException ex) {
				lineErrors.add(new LineError(i, line.productId(), ex.code(), ex.getMessage(), null));
			}
		}

		if (!lineErrors.isEmpty()) {
			throw InventoryException.unprocessableLines(
					"VOUCHER_VALIDATION_FAILED", "Một hoặc nhiều dòng trên phiếu nhập không hợp lệ.", lineErrors);
		}

		Map<String, Object> canonicalPayload = new LinkedHashMap<>();
		canonicalPayload.put("reasonCode", reason.name());
		canonicalPayload.put("reasonDetail", reasonDetail);
		canonicalPayload.put("sourceName", sourceName);
		canonicalPayload.put("note", note);
		canonicalPayload.put("lines", validatedLines.stream()
				.sorted(Comparator.comparing(ValidatedVoucherLine::productId))
				.map(l -> Map.of("productId", l.productId(), "quantity", l.quantity()))
				.toList());

		String hash = CanonicalRequestHasher.hash(
				InventoryOperationType.STOCK_IN, null, "create_stock_in", canonicalPayload);

		return voucherStore.createStockInVoucher(new StockInPersistenceCommand(
				cmd.tenantId(), cmd.actorUserId(), requestKey, hash,
				reason, reasonDetail, sourceName, note, validatedLines));
	}

	public record LineInput(UUID productId, BigDecimal quantity) {
	}

	public record Command(
			UUID tenantId,
			UUID actorUserId,
			String requestKey,
			String reasonCode,
			String reasonDetail,
			String sourceName,
			String note,
			List<LineInput> lines) {
	}
}
