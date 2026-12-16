package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.ReturnIncidentLinkPort;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Default Phase 2 implementation before Phase 4 Return Receiving (Plan 07) implements T14.
 * Fails closed when sourceIncidentId is supplied so unverified incident IDs are never silently accepted.
 */
@Component
public class FailClosedReturnIncidentLinkPort implements ReturnIncidentLinkPort {

	@Override
	public void validateIncidentForProduct(UUID tenantId, UUID incidentId, UUID productId) {
		throw InventoryException.conflict(
				"RETURN_INCIDENT_VERIFICATION_UNAVAILABLE",
				"Không thể xác minh mã sự cố trả hàng T14 khi phân hệ nhận hàng trả chưa được kích hoạt.");
	}

	@Override
	public void attachCompletedCount(UUID tenantId, UUID incidentId, UUID countId) {
		throw InventoryException.conflict(
				"RETURN_INCIDENT_VERIFICATION_UNAVAILABLE",
				"Không thể gắn kết quả kiểm kê vào sự cố T14 khi phân hệ nhận hàng trả chưa được kích hoạt.");
	}
}
