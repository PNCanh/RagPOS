package com.ragpos.product_service;

import com.ragpos.common.web.DomainException;
import com.ragpos.product_service.application.port.out.InventoryPort;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Replaces the HTTP inventory client with a recording stub; the wire format is covered by inventory-service tests. */
@TestConfiguration
public class StubInventoryConfig {

    public static class RecordingInventoryPort implements InventoryPort {
        public record Call(UUID tenantId, UUID actorUserId, UUID productId, String unitCode, int quantityScale) {
        }

        public final List<Call> calls = new ArrayList<>();
        public DomainException failWith;

        @Override
        public void initializeBalance(UUID tenantId, UUID actorUserId, UUID productId, String unitCode, int quantityScale) {
            if (failWith != null) {
                throw failWith;
            }
            calls.add(new Call(tenantId, actorUserId, productId, unitCode, quantityScale));
        }

        public void reset() {
            calls.clear();
            failWith = null;
        }
    }

    @Bean
    @Primary
    RecordingInventoryPort recordingInventoryPort() {
        return new RecordingInventoryPort();
    }
}
