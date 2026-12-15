package com.ragpos.report_service.application.service;

import com.ragpos.report_service.adapter.out.persistence.InboxRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Gives stuck, failed and waiting inbox rows another go (refunds whose order arrived late are picked up here too). */
@Component
public class InboxRetryScheduler {

    static final int MAX_ATTEMPTS = 20;

    private final InboxRepository inbox;
    private final InboxProcessor processor;

    public InboxRetryScheduler(InboxRepository inbox, InboxProcessor processor) {
        this.inbox = inbox;
        this.processor = processor;
    }

    @Scheduled(fixedDelayString = "${ragpos.report.inbox-retry-interval-ms:60000}", initialDelayString = "${ragpos.report.inbox-retry-interval-ms:60000}")
    public void retry() {
        for (UUID rowId : inbox.retryable(MAX_ATTEMPTS, OffsetDateTime.now().minusSeconds(5), 200)) {
            processor.process(rowId);
        }
    }
}
