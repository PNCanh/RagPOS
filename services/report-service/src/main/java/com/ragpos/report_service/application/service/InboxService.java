package com.ragpos.report_service.application.service;

import com.ragpos.report_service.adapter.out.persistence.InboxRepository;
import com.ragpos.report_service.adapter.out.persistence.InboxRepository.InboxRow;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Stores every delivery in inbox_events before anything is applied, in its own transaction, so a failure while
 * applying never loses the event. Redeliveries are recognised by (tenant, source, event_id); a redelivery with a
 * different payload is recorded as a conflict and never applied.
 */
@Service
public class InboxService {

    public enum Decision { NEW, DUPLICATE, CONFLICT }

    public record Recorded(UUID eventRowId, Decision decision, String status) {
    }

    private final InboxRepository inbox;

    public InboxService(InboxRepository inbox) {
        this.inbox = inbox;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Recorded record(UUID tenantId, String sourceService, UUID eventId, String eventType, int schemaVersion,
                           String sourceChannel, String businessReference, String payload) {
        String hash = sha256(payload);
        Optional<InboxRow> existing = inbox.find(tenantId, sourceService, eventId);
        if (existing.isEmpty()) {
            try {
                UUID rowId = inbox.insertReceived(tenantId, sourceService, eventId, eventType, schemaVersion, sourceChannel, businessReference, payload, hash);
                return new Recorded(rowId, Decision.NEW, "RECEIVED");
            } catch (DuplicateKeyException race) {
                existing = inbox.find(tenantId, sourceService, eventId);
            }
        }
        InboxRow row = existing.orElseThrow();
        if (row.payloadHash().equals(hash)) {
            return new Recorded(row.eventRowId(), Decision.DUPLICATE, row.status());
        }
        inbox.recordConflictingRedelivery(row.eventRowId(), payload);
        return new Recorded(row.eventRowId(), Decision.CONFLICT, "APPLIED".equals(row.status()) ? "APPLIED" : "CONFLICT");
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
