package com.ragpos.order_service.application.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;

@Service
public class FindOrder {

    private final Store store;

    public FindOrder(Store store) {
        this.store = store;
    }

    public Optional<Result> execute(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId) {
        return store.find(tenantId, actorUserId, canReadAll, orderId);
    }

    public interface Store {
        Optional<Result> find(UUID tenantId, UUID actorUserId, boolean canReadAll, UUID orderId);
    }

    public record Result(UUID orderId, String orderNumber, UUID createdBy, Instant createdAt,
                         String status, BigDecimal totalAmount, String currency) {
    }
}
