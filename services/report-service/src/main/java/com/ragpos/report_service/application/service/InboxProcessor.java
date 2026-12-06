package com.ragpos.report_service.application.service;

import com.ragpos.report_service.adapter.out.persistence.InboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** Runs {@link ReportIngestService#apply} and, when it throws, records the failure on the (already committed) inbox row. */
@Service
public class InboxProcessor {

    private static final Logger log = LoggerFactory.getLogger(InboxProcessor.class);

    private final ReportIngestService ingest;
    private final InboxRepository inbox;

    public InboxProcessor(ReportIngestService ingest, InboxRepository inbox) {
        this.ingest = ingest;
        this.inbox = inbox;
    }

    public String process(UUID eventRowId) {
        try {
            return ingest.apply(eventRowId);
        } catch (RuntimeException ex) {
            log.warn("Inbox row {} could not be applied: {}", eventRowId, ex.getMessage());
            inbox.markFailed(eventRowId, abbreviate(ex.getMessage()));
            return "FAILED";
        }
    }

    private static String abbreviate(String message) {
        if (message == null) {
            return "unknown error";
        }
        return message.length() > 1000 ? message.substring(0, 1000) : message;
    }
}
