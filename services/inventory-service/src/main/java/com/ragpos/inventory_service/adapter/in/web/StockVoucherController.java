package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.inventory_service.adapter.out.client.AuthProfileClient;
import com.ragpos.inventory_service.application.command.CompensateStockTransaction;
import com.ragpos.inventory_service.application.command.CreateStockInVoucher;
import com.ragpos.inventory_service.application.command.CreateStockOutVoucher;
import com.ragpos.inventory_service.application.command.ManageThreshold;
import com.ragpos.inventory_service.application.port.out.VoucherStore.CompensateResult;
import com.ragpos.inventory_service.application.port.out.VoucherStore.VoucherResult;
import com.ragpos.inventory_service.application.query.QueryInventoryBalances.InventoryBalanceView;
import com.ragpos.inventory_service.domain.model.InventoryException;
import tools.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory")
public class StockVoucherController {

	public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
	private static final String PERMISSION_STOCK_IN = "inventory.stock_in";
	private static final String PERMISSION_STOCK_OUT = "inventory.stock_out";
	private static final String PERMISSION_THRESHOLD_MANAGE = "inventory.threshold.manage";

	private final AuthProfileClient auth;
	private final CreateStockInVoucher createStockInVoucher;
	private final CreateStockOutVoucher createStockOutVoucher;
	private final CompensateStockTransaction compensateStockTransaction;
	private final ManageThreshold manageThreshold;

	public StockVoucherController(
			AuthProfileClient auth,
			CreateStockInVoucher createStockInVoucher,
			CreateStockOutVoucher createStockOutVoucher,
			CompensateStockTransaction compensateStockTransaction,
			ManageThreshold manageThreshold) {
		this.auth = auth;
		this.createStockInVoucher = createStockInVoucher;
		this.createStockOutVoucher = createStockOutVoucher;
		this.compensateStockTransaction = compensateStockTransaction;
		this.manageThreshold = manageThreshold;
	}

	@PostMapping("/vouchers/stock-in")
	public ResponseEntity<VoucherResult> createStockIn(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@RequestBody StockInRequest request) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_STOCK_IN);
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung phiếu nhập.");
		}
		List<CreateStockInVoucher.LineInput> lines = request.lines() == null
				? List.of()
				: request.lines().stream().map(l -> l == null ? null : new CreateStockInVoucher.LineInput(l.productId(), l.quantity())).toList();

		VoucherResult result = createStockInVoucher.execute(new CreateStockInVoucher.Command(
				profile.tenantId(), profile.userId(), idempotencyKey,
				request.reasonCode(), request.reasonDetail(), request.sourceName(), request.note(), lines));
		return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(result);
	}

	@PostMapping("/vouchers/stock-out")
	public ResponseEntity<VoucherResult> createStockOut(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@RequestBody StockOutRequest request) {
		AuthProfileClient.Profile profile = requirePermission(authorization, cookie, PERMISSION_STOCK_OUT);
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung phiếu xuất.");
		}
		List<CreateStockOutVoucher.LineInput> lines = request.lines() == null
				? List.of()
				: request.lines().stream().map(l -> l == null ? null : new CreateStockOutVoucher.LineInput(l.productId(), l.quantity())).toList();

		VoucherResult result = createStockOutVoucher.execute(new CreateStockOutVoucher.Command(
				profile.tenantId(), profile.userId(), idempotencyKey,
				request.reasonCode(), request.reasonDetail(), request.note(), lines));
		return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(result);
	}

	@PostMapping("/transactions/{transactionId}/compensate")
	public ResponseEntity<CompensateResult> compensate(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID transactionId,
			@RequestBody CompensateRequest request) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (!profile.isOwner()) {
			throw InventoryException.forbidden("OWNER_ONLY", "Chỉ Chủ hộ mới có quyền bù giao dịch kho.");
		}
		if (request == null) {
			throw InventoryException.badRequest("INVALID_REQUEST", "Thiếu nội dung giao dịch bù.");
		}
		CompensateResult result = compensateStockTransaction.execute(new CompensateStockTransaction.Command(
				profile.tenantId(), profile.userId(), true, transactionId,
				idempotencyKey, request.quantity(), request.reasonCode(), request.reasonDetail()));
		return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(result);
	}

	/**
	 * Parses JsonNode directly per D4-10 to strictly distinguish {} (400 missing field)
	 * from {"minimumQuantity": null} (clear threshold) and {"minimumQuantity": 0} (disable alert).
	 */
	@PutMapping("/balances/{productId}/threshold")
	public ResponseEntity<InventoryBalanceView> updateThreshold(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
			@PathVariable UUID productId,
			@RequestBody(required = false) JsonNode body) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (!profile.isOwner() || !profile.allows(PERMISSION_THRESHOLD_MANAGE)) {
			throw InventoryException.forbidden(
					"FORBIDDEN", "Chỉ Chủ hộ có quyền inventory.threshold.manage mới được thay đổi ngưỡng tồn kho.");
		}
		if (body == null || !body.isObject() || !body.has("minimumQuantity")) {
			throw InventoryException.badRequest(
					"VALIDATION_ERROR",
					"Thiếu trường minimumQuantity trong yêu cầu cập nhật ngưỡng.",
					Map.of("minimumQuantity", "Trường minimumQuantity là bắt buộc (nhập số >= 0 hoặc null để bỏ ngưỡng)."));
		}
		JsonNode minNode = body.get("minimumQuantity");
		BigDecimal minimumQuantity;
		if (minNode.isNull()) {
			minimumQuantity = null;
		} else if (minNode.isNumber()) {
			minimumQuantity = minNode.decimalValue();
		} else {
			throw InventoryException.badRequest(
					"VALIDATION_ERROR",
					"Ngưỡng tồn tối thiểu phải là giá trị số hợp lệ hoặc null.",
					Map.of("minimumQuantity", "Giá trị ngưỡng không hợp lệ."));
		}
		return ResponseEntity.ok(manageThreshold.update(
				profile.tenantId(), profile.userId(), true, productId, idempotencyKey, minimumQuantity));
	}

	private AuthProfileClient.Profile requirePermission(String authorization, String cookie, String permission) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (!profile.allows(permission)) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền thực hiện thao tác kho này.");
		}
		return profile;
	}

	public record LineDto(UUID productId, BigDecimal quantity) {
	}

	public record StockInRequest(
			String reasonCode,
			String reasonDetail,
			String sourceName,
			String note,
			List<LineDto> lines) {
	}

	public record StockOutRequest(
			String reasonCode,
			String reasonDetail,
			String note,
			List<LineDto> lines) {
	}

	public record CompensateRequest(BigDecimal quantity, String reasonCode, String reasonDetail) {
	}

	public record ThresholdRequest(BigDecimal minimumQuantity) {
	}
}
