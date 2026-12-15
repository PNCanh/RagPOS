package com.ragpos.customer_service.application.query;

import com.ragpos.customer_service.domain.model.CustomerStatus;

import java.time.Instant;
import java.util.UUID;

/** Public and internal representation; Sales reads only customerId, fullName and phone. */
public record CustomerView(
        UUID customerId,
        String fullName,
        String phone,
        String email,
        String address,
        CustomerStatus status,
        Instant createdAt,
        Instant updatedAt
) {
}
