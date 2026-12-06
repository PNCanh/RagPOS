package com.ragpos.report_service.adapter.in.web;

import com.ragpos.common.outbox.EventEnvelope;
import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.web.DomainException;
import com.ragpos.report_service.application.service.InboxProcessor;
import com.ragpos.report_service.application.service.InboxService;
import com.ragpos.report_service.application.service.InboxService.Recorded;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Inbox endpoint the Sales and Payment outbox relays post to. Always answers 200 once the event is stored, so a
 * relay never retries forever on a payload Report cannot apply; the inbox row carries the outcome.
 */
@RestController
@RequestMapping("/internal/events")
public class InternalEventController {

    public record InboxReceipt(UUID eventRowId, String status) {
    }

    private final InboxService inboxService;
    private final InboxProcessor processor;

    public InternalEventController(InboxService inboxService, InboxProcessor processor) {
        this.inboxService = inboxService;
        this.processor = processor;
    }

    @PostMapping
    public InboxReceipt receive(AuthenticatedPrincipal principal, @RequestBody EventEnvelope envelope) {
        if (envelope.eventId() == null || envelope.tenantId() == null || envelope.eventType() == null || envelope.payload() == null) {
            throw DomainException.badRequest("INVALID_EVENT", "Sự kiện thiếu eventId, tenantId, eventType hoặc payload.");
        }
        String source = envelope.sourceService() != null ? envelope.sourceService()
                : principal.sourceService() != null ? principal.sourceService() : "unknown";
        Recorded recorded = inboxService.record(envelope.tenantId(), source, envelope.eventId(), envelope.eventType(),
                Math.max(envelope.schemaVersion(), 1), "EVENT", envelope.aggregateType() + ":" + envelope.aggregateId(), envelope.payload().toString());
        if (recorded.decision() == InboxService.Decision.NEW) {
            return new InboxReceipt(recorded.eventRowId(), processor.process(recorded.eventRowId()));
        }
        return new InboxReceipt(recorded.eventRowId(), recorded.status());
    }
}
