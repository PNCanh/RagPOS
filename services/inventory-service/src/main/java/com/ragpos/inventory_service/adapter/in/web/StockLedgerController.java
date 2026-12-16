package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.inventory_service.adapter.out.persistence.OperationRequestSupport;
import com.ragpos.inventory_service.adapter.out.client.AuthProfileClient;
import com.ragpos.inventory_service.application.port.out.LedgerQueryStore.LedgerFilter;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore;
import com.ragpos.inventory_service.application.port.out.OperationLookupStore.OperationStatusView;
import com.ragpos.inventory_service.application.query.QueryStockLedger;
import com.ragpos.inventory_service.application.query.QueryStockLedger.LedgerEntryView;
import com.ragpos.inventory_service.application.query.QueryStockLedger.PagedLedgerView;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryOperationType;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory")
public class StockLedgerController {

	private static final String PERMISSION_HISTORY_READ = "inventory.history.read";

	private final AuthProfileClient auth;
	private final QueryStockLedger queryLedger;
	private final OperationLookupStore operationLookupStore;

	public StockLedgerController(
			AuthProfileClient auth,
			QueryStockLedger queryLedger,
			OperationLookupStore operationLookupStore) {
		this.auth = auth;
		this.queryLedger = queryLedger;
		this.operationLookupStore = operationLookupStore;
	}

	@GetMapping("/ledger/stock")
	public ResponseEntity<PagedLedgerView> searchLedger(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam(value = "productId", required = false) UUID productId,
			@RequestParam(value = "movementType", required = false) String movementType,
			@RequestParam(value = "actorUserId", required = false) UUID actorUserId,
			@RequestParam(value = "voucherId", required = false) UUID voucherId,
			@RequestParam(value = "voucherCode", required = false) String voucherCode,
			@RequestParam(value = "orderId", required = false) UUID orderId,
			@RequestParam(value = "from", required = false) Instant from,
			@RequestParam(value = "to", required = false) Instant to,
			@RequestParam(value = "page", defaultValue = "0") int page,
			@RequestParam(value = "size", defaultValue = "20") int size) {
		AuthProfileClient.Profile profile = requireHistoryRead(authorization, cookie);
		return ResponseEntity.ok(queryLedger.search(new LedgerFilter(
				profile.tenantId(), productId, movementType, actorUserId,
				voucherId, voucherCode, orderId, from, to, page, size)));
	}

	@GetMapping("/ledger/stock/{transactionId}")
	public ResponseEntity<LedgerEntryView> getTransactionDetail(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@PathVariable UUID transactionId) {
		AuthProfileClient.Profile profile = requireHistoryRead(authorization, cookie);
		return ResponseEntity.ok(queryLedger.getDetail(profile.tenantId(), transactionId));
	}

	@GetMapping("/operations/{operationType}/{requestKey}")
	public ResponseEntity<OperationStatusView> lookupOperation(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@PathVariable String operationType,
			@PathVariable String requestKey) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		OperationStatusView view = operationLookupStore.findPublicByKey(
						profile.tenantId(),
						operationType,
						requestKey,
						profile.userId(),
						profile.isOwner(),
						profile.permissions())
				.orElseGet(() -> OperationStatusView.notFound(
						InventoryOperationType.fromCode(operationType).name(),
						OperationRequestSupport.normalizeRequestKey(requestKey)));
		return ResponseEntity.ok(view);
	}

	private AuthProfileClient.Profile requireHistoryRead(String authorization, String cookie) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (!profile.allows(PERMISSION_HISTORY_READ)) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền xem sổ biến động kho.");
		}
		return profile;
	}
}
