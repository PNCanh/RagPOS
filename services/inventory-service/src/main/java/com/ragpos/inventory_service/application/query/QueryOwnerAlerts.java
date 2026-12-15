package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.application.port.out.AlertStore;
import com.ragpos.inventory_service.application.port.out.AlertStore.AlertFeedResult;
import com.ragpos.inventory_service.application.port.out.AlertStore.AlertView;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Owner alert feed for 15s FE polling (XN-DESIGN-01).
 * Reading alerts NEVER automatically transitions UNREAD -> READ.
 */
@Service
public class QueryOwnerAlerts {

	private final AlertStore alertStore;
	private final Clock clock;

	@Autowired
	public QueryOwnerAlerts(AlertStore alertStore) {
		this(alertStore, Clock.systemUTC());
	}

	public QueryOwnerAlerts(AlertStore alertStore, Clock clock) {
		this.alertStore = alertStore;
		this.clock = clock;
	}

	public PollAlertsResponse listForOwner(UUID tenantId, String statusFilter, int limit) {
		return listForOwner(tenantId, null, statusFilter, 0, limit);
	}

	public PollAlertsResponse listForOwner(
			UUID tenantId,
			Boolean unacknowledgedOnly,
			String statusFilter,
			int page,
			int size) {
		AlertFeedResult feed = alertStore.findAlerts(tenantId, unacknowledgedOnly, statusFilter, page, size);
		return new PollAlertsResponse(
				feed.items(),
				feed.unacknowledgedCount(),
				feed.unreadCount(),
				feed.page(),
				feed.size(),
				feed.totalElements(),
				feed.totalPages(),
				clock.instant());
	}

	public AlertView acknowledge(UUID tenantId, UUID alertId, UUID ownerUserId) {
		return alertStore.acknowledgeAlert(tenantId, alertId, ownerUserId);
	}

	public record PollAlertsResponse(
			List<AlertView> items,
			long unacknowledgedCount,
			long unreadCount,
			int page,
			int size,
			long totalElements,
			int totalPages,
			Instant polledAt) {
		public PollAlertsResponse(List<AlertView> items, long unreadCount, Instant polledAt) {
			this(items, unreadCount, unreadCount, 0, Math.max(items.size(), 1), items.size(), items.isEmpty() ? 0 : 1, polledAt);
		}
	}
}
