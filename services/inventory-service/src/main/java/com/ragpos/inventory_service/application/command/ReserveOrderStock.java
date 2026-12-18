package com.ragpos.inventory_service.application.command;

import com.ragpos.inventory_service.adapter.out.persistence.CanonicalRequestHasher;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient;
import com.ragpos.inventory_service.application.port.out.ProductCatalogClient.ProductSummary;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ExpectedPriceItem;
import com.ragpos.inventory_service.application.port.out.ReservationStore.FinalizeVerifyOutcome;
import com.ragpos.inventory_service.application.port.out.ReservationStore.PendingPostCheckRecord;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReserveHoldCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReserveLineInput;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReserveOperationCheck;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryException.LineError;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Atomic 10-minute order stock reservation with P15 2-phase live price/status check (V2-07, V3-06).
 */
@Service
public class ReserveOrderStock {

	public static final Duration RESERVATION_TTL = Duration.ofMinutes(10);

	private final ReservationStore store;
	private final ProductCatalogClient catalog;
	private final Clock clock;

	@Autowired
	public ReserveOrderStock(ReservationStore store, ProductCatalogClient catalog, Clock clock) {
		this.store = store;
		this.catalog = catalog;
		this.clock = clock;
	}

	public ReserveOrderStock(
			ReservationStore store,
			ProductCatalogClient catalog,
			ObjectMapper ignoredMapper,
			Clock clock) {
		this(store, catalog, clock);
	}

	public ReservationResult execute(ReserveCommand cmd) {
		validateCommand(cmd);
		String requestHash = CanonicalRequestHasher.hash(
				InventoryOperationType.RESERVE_ORDER, cmd.orderId(), "RESERVE", canonicalPayload(cmd));

		ReserveOperationCheck existing = store.beginOrReplayReserve(
				cmd.tenantId(), cmd.orderId(), cmd.operationId(), requestHash, cmd.callerService());

		if (existing instanceof ReserveOperationCheck.AlreadySucceeded ok) {
			return ok.result();
		}
		if (existing instanceof ReserveOperationCheck.ResumePostCheck resume) {
			return verifyAndFinalizePostCheck(
					cmd.tenantId(),
					resume.reservationId(),
					cmd.operationId(),
					resume.expiresAt(),
					resume.expectedPrices());
		}

		// Step 1: Pre-check live Product catalog outside DB transaction
		List<UUID> productIds = cmd.items().stream().map(ReserveCommand.ReserveLine::productId).distinct().toList();
		Map<UUID, ProductSummary> preCheckProducts = catalog.findByIds(cmd.tenantId(), productIds);

		List<ReserveLineInput> holdLines = new ArrayList<>(cmd.items().size());
		for (int i = 0; i < cmd.items().size(); i++) {
			ReserveCommand.ReserveLine line = cmd.items().get(i);
			LineError preErr = checkProductSnapshot(
					i,
					line.orderItemId(),
					line.productId(),
					line.quantity(),
					line.unitCode(),
					line.quantityScale(),
					line.expectedUnitPrice(),
					line.expectedProductVersion(),
					preCheckProducts.get(line.productId()));
			BigDecimal scaledQty = InventoryRules.validatePositiveQuantity(
					line.quantity(), line.quantityScale(), "items[" + i + "].quantity", "Số lượng giữ hàng");
			holdLines.add(new ReserveLineInput(
					i,
					line.orderItemId(),
					line.productId(),
					scaledQty,
					line.unitCode().trim(),
					line.quantityScale(),
					line.expectedUnitPrice(),
					line.expectedProductVersion(),
					preErr));
		}

		// Step 2: Atomic DB TX reserving S->R as ACTIVE + PENDING_POST_CHECK
		Instant now = clock.instant();
		PendingPostCheckRecord pending = store.holdStockPendingPostCheck(new ReserveHoldCommand(
				cmd.tenantId(),
				cmd.orderId(),
				cmd.operationId(),
				requestHash,
				cmd.callerService(),
				holdLines,
				now,
				now.plus(RESERVATION_TTL)));

		// Step 3: Post-check outside DB TX, then TX3 verify/compensate
		return verifyAndFinalizePostCheck(
				pending.tenantId(),
				pending.reservationId(),
				pending.operationId(),
				pending.expiresAt(),
				pending.expectedPrices());
	}

	public ReservationResult verifyAndFinalizePostCheck(
			UUID tenantId,
			UUID reservationId,
			UUID operationId,
			Instant expiresAt,
			List<ExpectedPriceItem> expectedPrices) {
		List<UUID> productIds = expectedPrices.stream().map(ExpectedPriceItem::productId).distinct().toList();
		Map<UUID, ProductSummary> postProducts = catalog.findByIds(tenantId, productIds);

		Instant now = clock.instant();
		if (!now.isBefore(expiresAt)) {
			store.expireDuringPostCheck(tenantId, reservationId, operationId, now);
			throw InventoryException.conflict(
					"RESERVATION_EXPIRED_DURING_VERIFICATION",
					"Giữ chỗ đã quá hạn 10 phút trong lúc đối chiếu giá/trạng thái sản phẩm.");
		}

		List<LineError> mismatches = new ArrayList<>();
		for (ExpectedPriceItem item : expectedPrices) {
			LineError err = checkProductSnapshot(
					item.lineIndex(),
					item.orderItemId(),
					item.productId(),
					null,
					item.unitCode(),
					item.quantityScale(),
					item.expectedUnitPrice(),
					item.expectedProductVersion(),
					postProducts.get(item.productId()));
			if (err != null) {
				mismatches.add(err);
			}
		}

		if (!mismatches.isEmpty()) {
			String primaryCode = mismatches.stream()
					.anyMatch(e -> "PRICE_CHANGED_BEFORE_RESERVE".equals(e.code()))
					? "PRICE_CHANGED_BEFORE_RESERVE"
					: mismatches.getFirst().code();
			String message = "Giá hoặc trạng thái sản phẩm vừa thay đổi khi đang giữ hàng; đã tự động giải phóng giữ chỗ.";
			store.compensatePriceMismatch(tenantId, reservationId, operationId, primaryCode, message, now, mismatches);
			throw InventoryException.conflictLines(primaryCode, message, mismatches);
		}

		FinalizeVerifyOutcome outcome = store.finalizeVerified(tenantId, reservationId, operationId, now);
		if (outcome instanceof FinalizeVerifyOutcome.Verified verified) {
			return verified.result();
		}
		if (outcome instanceof FinalizeVerifyOutcome.ExpiredDuringVerification) {
			// D12-05: Throw outside @Transactional so EXPIRED state and R decrement stay committed.
			throw InventoryException.conflict(
					"RESERVATION_EXPIRED_DURING_VERIFICATION",
					"Giữ chỗ đã quá hạn 10 phút trước khi chốt xác minh giá.");
		}
		throw InventoryException.serviceUnavailable(
				"RESERVATION_VERIFY_UNKNOWN", "Không xác định được kết quả xác minh giá giữ chỗ.");
	}

	private static LineError checkProductSnapshot(
			int lineIndex,
			UUID orderItemId,
			UUID productId,
			BigDecimal requestedQty,
			String expectedUnit,
			int expectedScale,
			BigDecimal expectedUnitPrice,
			Long expectedVersion,
			ProductSummary live) {
		if (live == null) {
			return new LineError(
					lineIndex, productId, "PRODUCT_NOT_FOUND",
					"Sản phẩm không còn tồn tại trong danh mục.",
					null, orderItemId, requestedQty, null, "NOT_FOUND");
		}
		if (!"ACTIVE".equalsIgnoreCase(live.status())) {
			return new LineError(
					lineIndex, productId, "PRODUCT_NOT_ACTIVE",
					"Sản phẩm đã ngừng kinh doanh hoặc không ở trạng thái đang bán.",
					null, orderItemId, requestedQty, live.sellingPrice(), live.status());
		}
		if (!expectedUnit.trim().equals(live.unitCode()) || expectedScale != live.quantityScale()) {
			return new LineError(
					lineIndex, productId, "PRODUCT_METADATA_MISMATCH",
					"Đơn vị tính hoặc quy tắc làm tròn sản phẩm vừa thay đổi.",
					null, orderItemId, requestedQty, live.sellingPrice(), live.status());
		}
		if (live.sellingPrice() == null || live.sellingPrice().compareTo(expectedUnitPrice) != 0) {
			return new LineError(
					lineIndex, productId, "PRICE_CHANGED_BEFORE_RESERVE",
					"Giá bán sản phẩm vừa thay đổi trước khi giữ hàng.",
					null, orderItemId, requestedQty, live.sellingPrice(), live.status());
		}
		if (expectedVersion != null && (live.version() == null || !expectedVersion.equals(live.version()))) {
			return new LineError(
					lineIndex, productId, "PRICE_CHANGED_BEFORE_RESERVE",
					"Phiên bản thông tin/giá bán sản phẩm vừa thay đổi.",
					null, orderItemId, requestedQty, live.sellingPrice(), live.status());
		}
		return null;
	}

	private static void validateCommand(ReserveCommand cmd) {
		if (cmd == null || cmd.tenantId() == null || cmd.orderId() == null || cmd.operationId() == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu thông tin định danh đơn hàng hoặc thao tác giữ kho.");
		}
		if (cmd.callerService() == null || cmd.callerService().isBlank()) {
			throw InventoryException.unauthorized("INVALID_INTERNAL_CREDENTIAL", "Thiếu danh tính dịch vụ gọi.");
		}
		if (cmd.items() == null || cmd.items().isEmpty()) {
			throw InventoryException.badRequest("ITEMS_REQUIRED", "Đơn hàng phải có ít nhất một dòng sản phẩm để giữ kho.");
		}
		if (cmd.items().size() > 200) {
			throw InventoryException.badRequest("TOO_MANY_ITEMS", "Mỗi lượt giữ hàng tối đa 200 dòng sản phẩm.");
		}
		Set<UUID> seenOrderItems = new HashSet<>();
		Set<UUID> seenProducts = new HashSet<>();
		for (int i = 0; i < cmd.items().size(); i++) {
			ReserveCommand.ReserveLine line = cmd.items().get(i);
			if (line == null || line.orderItemId() == null || line.productId() == null) {
				throw InventoryException.badRequest("INVALID_LINE", "Thiếu orderItemId hoặc productId ở dòng " + (i + 1));
			}
			if (!seenOrderItems.add(line.orderItemId())) {
				throw InventoryException.badRequest("DUPLICATE_ORDER_ITEM", "Trùng orderItemId trong yêu cầu giữ hàng.");
			}
			if (!seenProducts.add(line.productId())) {
				throw InventoryException.badRequest("DUPLICATE_ORDER_PRODUCT", "Trùng productId trong yêu cầu giữ hàng.");
			}
			if (line.unitCode() == null || line.unitCode().isBlank()) {
				throw InventoryException.badRequest("UNIT_REQUIRED", "Thiếu đơn vị tính ở dòng " + (i + 1));
			}
			if (line.quantityScale() != 0 && line.quantityScale() != 3) {
				throw InventoryException.badRequest("INVALID_QUANTITY_SCALE", "quantityScale chỉ hỗ trợ 0 hoặc 3.");
			}
			if (line.expectedUnitPrice() == null || line.expectedUnitPrice().signum() <= 0
					|| line.expectedUnitPrice().stripTrailingZeros().scale() > 0) {
				throw InventoryException.badRequest("EXPECTED_PRICE_REQUIRED", "Giá bán kỳ vọng không hợp lệ ở dòng " + (i + 1));
			}
			InventoryRules.validatePositiveQuantity(
					line.quantity(), line.quantityScale(), "items[" + i + "].quantity", "Số lượng giữ hàng");
		}
	}

	private static Map<String, Object> canonicalPayload(ReserveCommand cmd) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("orderId", cmd.orderId().toString());
		List<Map<String, Object>> lines = new ArrayList<>(cmd.items().size());
		for (ReserveCommand.ReserveLine line : cmd.items()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("orderItemId", line.orderItemId().toString());
			m.put("productId", line.productId().toString());
			m.put("quantity", line.quantity().stripTrailingZeros().toPlainString());
			m.put("unitCode", line.unitCode().trim());
			m.put("quantityScale", line.quantityScale());
			m.put("expectedUnitPrice", line.expectedUnitPrice().stripTrailingZeros().toPlainString());
			if (line.expectedProductVersion() != null) {
				m.put("expectedProductVersion", line.expectedProductVersion());
			}
			lines.add(m);
		}
		root.put("items", lines);
		return root;
	}

	public record ReserveCommand(
			UUID tenantId,
			UUID orderId,
			UUID operationId,
			String callerService,
			List<ReserveLine> items) {

		public record ReserveLine(
				UUID orderItemId,
				UUID productId,
				BigDecimal quantity,
				String unitCode,
				int quantityScale,
				BigDecimal expectedUnitPrice,
				Long expectedProductVersion) {
		}
	}
}
