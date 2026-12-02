package com.ragpos.order_service.application.port.out;

import java.util.Optional;
import java.util.UUID;

/** Customer Service lookup (FR-POS05). */
public interface CustomerPort {

    record CustomerSnapshot(UUID customerId, String fullName, String phone) {
    }

    Optional<CustomerSnapshot> findById(UUID tenantId, UUID actorUserId, UUID customerId);
}
