package com.ragpos.order_service.application.query;

import com.ragpos.order_service.adapter.out.persistence.entity.OrderHistoryEntity;
import com.ragpos.order_service.application.port.out.PaymentPort.PaymentSnapshot;
import com.ragpos.order_service.domain.model.OrderStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** FR-POS09 detail: the order, its audit trail and the payment it was settled with (null when none). */
public record OrderDetailView(OrderView order, List<HistoryEntry> history, PaymentSnapshot payment) {

    public record HistoryEntry(UUID historyId, String action, OrderStatus oldStatus, OrderStatus newStatus, UUID actorUserId,
                               String sourceService, Map<String, Object> details, Instant occurredAt) {
        public static HistoryEntry of(OrderHistoryEntity h) {
            return new HistoryEntry(h.getHistoryId(), h.getAction(), h.getOldStatus(), h.getNewStatus(), h.getActorUserId(),
                    h.getSourceService(), h.getDetails(), h.getOccurredAt());
        }
    }
}
