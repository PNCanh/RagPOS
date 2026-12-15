package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.inventory_service.adapter.out.client.AuthProfileClient;
import com.ragpos.inventory_service.application.port.out.AlertStore.AlertView;
import com.ragpos.inventory_service.application.query.QueryOwnerAlerts;
import com.ragpos.inventory_service.application.query.QueryOwnerAlerts.PollAlertsResponse;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory/alerts")
public class InventoryAlertController {

	private final AuthProfileClient auth;
	private final QueryOwnerAlerts queryOwnerAlerts;

	public InventoryAlertController(AuthProfileClient auth, QueryOwnerAlerts queryOwnerAlerts) {
		this.auth = auth;
		this.queryOwnerAlerts = queryOwnerAlerts;
	}

	@GetMapping
	public ResponseEntity<PollAlertsResponse> listAlerts(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@RequestParam(value = "unacknowledgedOnly", required = false) Boolean unacknowledgedOnly,
			@RequestParam(value = "status", required = false) String status,
			@RequestParam(value = "page", defaultValue = "0") int page,
			@RequestParam(value = "size", defaultValue = "50") int size) {
		AuthProfileClient.Profile owner = requireOwner(authorization, cookie);
		return ResponseEntity.ok(queryOwnerAlerts.listForOwner(owner.tenantId(), unacknowledgedOnly, status, page, size));
	}

	@PostMapping("/{alertId}/acknowledge")
	public ResponseEntity<AlertView> acknowledgeAlert(
			@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestHeader(value = HttpHeaders.COOKIE, required = false) String cookie,
			@PathVariable UUID alertId) {
		AuthProfileClient.Profile owner = requireOwner(authorization, cookie);
		return ResponseEntity.ok(queryOwnerAlerts.acknowledge(owner.tenantId(), alertId, owner.userId()));
	}

	private AuthProfileClient.Profile requireOwner(String authorization, String cookie) {
		AuthProfileClient.Profile profile = auth.authenticate(authorization, cookie);
		if (!profile.isOwner()) {
			throw InventoryException.forbidden("OWNER_ONLY", "Chỉ Chủ hộ mới có quyền xem và xác nhận cảnh báo kho.");
		}
		return profile;
	}
}
