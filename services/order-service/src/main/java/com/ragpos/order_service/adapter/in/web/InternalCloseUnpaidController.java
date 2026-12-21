package com.ragpos.order_service.adapter.in.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;
import com.ragpos.order_service.application.command.ManageReturns;
import com.ragpos.order_service.application.query.ReturnView;

import com.ragpos.common.outbox.EventEnvelope;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.ApplyReservationExpired;
import com.ragpos.order_service.application.command.VerifyAndCloseUnpaid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@RestController
class InternalCloseUnpaidController {

    private final VerifyAndCloseUnpaid close;
    private final ApplyReservationExpired expiry;
    private final ObjectMapper objectMapper;
    private final byte[] inventoryCredential;
    private final ManageReturns.Store returns;

    InternalCloseUnpaidController(VerifyAndCloseUnpaid close, ApplyReservationExpired expiry, ObjectMapper objectMapper, ManageReturns.Store returns,
            @Value("${ORDER_INVENTORY_CLOSE_CREDENTIAL:}") String inventoryCredential) {
        this.close = close;
        this.returns = returns;
        this.expiry = expiry;
        this.objectMapper = objectMapper;
        this.inventoryCredential = inventoryCredential.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/internal/orders/{orderId}/verify-and-close-unpaid")
    VerifyAndCloseUnpaid.Result verify(
            @RequestHeader(name = "X-Internal-Service-Credential", required = false) String credential,
            @RequestHeader(name = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @PathVariable UUID orderId,
            @RequestBody CloseRequest body) {
        requireInventory(credential, tenantId, body.tenantId());
        if (!orderId.equals(body.orderId()) || body.reservationId() == null) {
            throw DomainException.badRequest("INVALID_RESERVATION_REQUEST", "Order and reservation IDs are required.");
        }
        return close.execute(tenantId, orderId, body.reservationId(), key);
    }

    @PostMapping("/internal/orders/events")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void receive(
            @RequestHeader(name = "X-Internal-Service-Credential", required = false) String credential,
            @RequestHeader(name = "X-Tenant-Id", required = false) UUID tenantId,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID key,
            @RequestBody EventEnvelope event) {
        requireInventory(credential, tenantId, event.tenantId());
        if ("RETURN_DISCREPANCY_REPORTED".equals(event.eventType())) {
            if (key == null || !key.equals(event.eventId()) || !"inventory-service".equals(event.sourceService())
                    || !"RETURN_INCIDENT".equals(event.aggregateType()) || event.schemaVersion()!=1
                    || event.occurredAt()==null || event.aggregateId()==null || event.payload()==null
                    || !event.payload().isObject()) throw invalidEvent();
            ReturnView.Incident incident;
            try {
                incident = objectMapper.treeToValue(event.payload(), ReturnView.Incident.class);
            } catch (JacksonException ex) {
                throw invalidEvent();
            }
            if (!event.aggregateId().equals(incident.incidentId()) || incident.orderId()==null || incident.returnId()==null
                    || incident.receiptId()==null || incident.receiptItemId()==null || incident.productId()==null
                    || incident.description()==null || incident.description().isBlank() || incident.description().length()>500
                    || incident.discrepancyType()==null || !java.util.Set.of("WRONG_QUANTITY","WRONG_CLASSIFICATION","OTHER")
                            .contains(incident.discrepancyType())) throw invalidEvent();
            returns.discrepancy(tenantId,key,incident);
            return;
        }
        if (key == null || !key.equals(event.eventId()) || !"inventory-service".equals(event.sourceService())
                || !"RESERVATION_EXPIRED".equals(event.eventType()) || event.schemaVersion() != 1
                || !"RESERVATION".equals(event.aggregateType()) || event.aggregateId() == null
                || event.occurredAt() == null || event.payload() == null || !event.payload().isObject()) {
            throw invalidEvent();
        }
        ExpiryPayload payload;
        try {
            payload = objectMapper.treeToValue(event.payload(), ExpiryPayload.class);
        } catch (JacksonException exception) {
            throw invalidEvent();
        }
        if (!event.aggregateId().equals(payload.reservationId()) || payload.orderId() == null
                || payload.expiredAt() == null || !"EXPIRED".equals(payload.reasonCode())) {
            throw invalidEvent();
        }
        expiry.receive(new ApplyReservationExpired.Event(tenantId, key, payload.orderId(),
                payload.reservationId(), payload.expiredAt()));
    }

    private void requireInventory(String credential, UUID tenantId, UUID bodyTenantId) {
        if (inventoryCredential.length == 0 || credential == null || !MessageDigest.isEqual(inventoryCredential,
                credential.getBytes(StandardCharsets.UTF_8))) {
            throw DomainException.unauthorized("INVALID_SERVICE_CREDENTIAL", "Inventory credential is required.");
        }
        if (tenantId == null || !tenantId.equals(bodyTenantId)) {
            throw DomainException.forbidden("TENANT_MISMATCH", "Authenticated tenant must match the request.");
        }
    }

    private static DomainException invalidEvent() {
        return DomainException.badRequest("INVALID_RESERVATION_EVENT", "Invalid RESERVATION_EXPIRED event.");
    }

    record CloseRequest(UUID tenantId, UUID orderId, UUID reservationId) {
    }

    private record ExpiryPayload(UUID reservationId, UUID orderId, Instant expiredAt, String reasonCode) {
    }
}
