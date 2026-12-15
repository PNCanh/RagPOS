package com.ragpos.inventory_service.application.port.out;

import com.ragpos.inventory_service.domain.model.InventoryAlertType;
import com.ragpos.inventory_service.domain.model.StockOutReason;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AlertStore {

	UUID createDamageLossAlert(
			UUID tenantId,
			InventoryAlertType alertType,
			UUID voucherId,
			UUID sourceOperationId,
			UUID actorUserId,
			StockOutReason reasonCode,
			String summaryPayloadJson);

	AlertFeedResult findAlerts(UUID tenantId, Boolean unacknowledgedOnly, String statusFilter, int page, int size);

	AlertView acknowledgeAlert(UUID tenantId, UUID alertId, UUID ownerUserId);

	record AlertView(
			UUID alertId,
			InventoryAlertType alertType,
			String referenceType,
			UUID referenceId,
			String title,
			UUID voucherId,
			UUID actorUserId,
			String reasonCode,
			String summaryPayloadJson,
			String status,
			Instant acknowledgedAt,
			UUID acknowledgedBy,
			Instant createdAt) {
	}

	record AlertFeedResult(
			List<AlertView> items,
			long unacknowledgedCount,
			long unreadCount,
			int page,
			int size,
			long totalElements,
			int totalPages) {
	}
}
