package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.inventory_service.adapter.out.client.AuthProfileClient;
import com.ragpos.inventory_service.application.query.QueryInventoryBalances;
import com.ragpos.inventory_service.application.query.QueryInventoryBalances.BalanceListResponse;
import com.ragpos.inventory_service.application.query.QueryInventoryBalances.InventoryBalanceView;
import com.ragpos.inventory_service.domain.model.InventoryException;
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
public class InventoryBalanceController {

	private static final String PERMISSION_INVENTORY_READ = "inventory.read";

	private final AuthProfileClient auth;
	private final QueryInventoryBalances queryBalances;

	public InventoryBalanceController(AuthProfileClient auth, QueryInventoryBalances queryBalances) {
		this.auth = auth;
		this.queryBalances = queryBalances;
	}

	@GetMapping("/balances")
	public ResponseEntity<BalanceListResponse> listBalances(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam(value = "q", required = false) String query,
			@RequestParam(value = "underThreshold", required = false) Boolean underThreshold,
			@RequestParam(value = "belowThreshold", required = false) Boolean belowThreshold,
			@RequestParam(value = "includeZeroDiscontinued", defaultValue = "false") boolean includeZeroDiscontinued,
			@RequestParam(value = "page", defaultValue = "0") int page,
			@RequestParam(value = "size", defaultValue = "20") int size) {
		AuthProfileClient.Profile profile = requireRead(authorization, cookie);
		Boolean effectiveUnderThreshold = underThreshold != null ? underThreshold : belowThreshold;
		return ResponseEntity.ok(queryBalances.list(
				profile.tenantId(), query, effectiveUnderThreshold, includeZeroDiscontinued, page, size));
	}

	@GetMapping("/balances/{productId}")
	public ResponseEntity<InventoryBalanceView> getBalanceDetail(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@PathVariable UUID productId) {
		AuthProfileClient.Profile profile = requireRead(authorization, cookie);
		return ResponseEntity.ok(queryBalances.getDetail(profile.tenantId(), productId));
	}

	@GetMapping("/scan")
	public ResponseEntity<InventoryBalanceView> scanBarcode(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam("barcode") String barcode) {
		AuthProfileClient.Profile profile = requireRead(authorization, cookie);
		return ResponseEntity.ok(queryBalances.scanByBarcode(profile.tenantId(), barcode));
	}

	private AuthProfileClient.Profile requireRead(String authorization, String cookie) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (!profile.allows(PERMISSION_INVENTORY_READ)) {
			throw InventoryException.forbidden("FORBIDDEN", "Không có quyền xem tồn kho.");
		}
		return profile;
	}
}
