package com.ragpos.report_service.application.service;

import com.ragpos.report_service.adapter.out.persistence.InboxRepository;
import com.ragpos.report_service.adapter.out.persistence.ReportFactRepository;
import com.ragpos.report_service.adapter.out.persistence.SyncStateRepository;
import com.ragpos.report_service.adapter.out.persistence.SyncStateRepository.SyncState;
import com.ragpos.report_service.application.port.out.SourceFeeds.CompletedOrder;
import com.ragpos.report_service.application.port.out.SourceFeeds.FeedPage;
import com.ragpos.report_service.application.port.out.SourceFeeds.PaymentFeedPort;
import com.ragpos.report_service.application.port.out.SourceFeeds.SalesFeedPort;
import com.ragpos.report_service.application.port.out.SourceFeeds.SucceededRefund;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * FR-REP06: every few minutes, for each tenant Report knows, pull completed orders from Sales and succeeded refunds
 * from Payment since the tenant's safe cursors and feed whatever is missing through the same inbox path as events.
 * Cursors only advance when the run leaves nothing unresolved for the tenant.
 */
@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);
    static final String SOURCE_SALES = "order-service";
    static final String SOURCE_PAYMENT = "payment-service";
    private static final int MAX_PAGES = 50;

    public record RunSummary(UUID runId, String status, int addedOrders, int addedRefunds, int unresolved) {
    }

    private final SyncStateRepository syncStates;
    private final ReportFactRepository facts;
    private final InboxRepository inbox;
    private final InboxService inboxService;
    private final InboxProcessor processor;
    private final SalesFeedPort sales;
    private final PaymentFeedPort payments;
    private final ObjectMapper objectMapper;

    public ReconciliationService(SyncStateRepository syncStates, ReportFactRepository facts, InboxRepository inbox, InboxService inboxService,
                                 InboxProcessor processor, SalesFeedPort sales, PaymentFeedPort payments, ObjectMapper objectMapper) {
        this.syncStates = syncStates;
        this.facts = facts;
        this.inbox = inbox;
        this.inboxService = inboxService;
        this.processor = processor;
        this.sales = sales;
        this.payments = payments;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelayString = "${ragpos.report.reconcile-interval-ms:300000}", initialDelayString = "${ragpos.report.reconcile-interval-ms:300000}")
    public void reconcileAll() {
        for (SyncState state : syncStates.all()) {
            try {
                reconcile(state.tenantId());
            } catch (RuntimeException ex) {
                log.warn("Reconciliation for tenant {} failed: {}", state.tenantId(), ex.getMessage());
            }
        }
    }

    public RunSummary reconcile(UUID tenantId) {
        SyncState state = syncStates.find(tenantId).orElseThrow(() -> new IllegalArgumentException("Unknown tenant " + tenantId));
        Map<String, String> cursors = readCursors(state.safeSourceCursors());
        Instant ordersSince = cursor(cursors, "orders");
        Instant refundsSince = cursor(cursors, "refunds");
        UUID runId = syncStates.startRun(tenantId, toJson(cursors));
        int addedOrders = 0;
        int addedRefunds = 0;
        Instant maxCompleted = ordersSince;
        Instant maxRefunded = refundsSince;
        try {
            for (int page = 0; page < MAX_PAGES; page++) {
                FeedPage<CompletedOrder> feed = sales.completedSince(tenantId, ordersSince, page);
                for (CompletedOrder order : feed.items()) {
                    if (order.completedAt() != null && order.completedAt().isAfter(maxCompleted)) {
                        maxCompleted = order.completedAt();
                    }
                    if (!facts.orderExists(tenantId, order.orderId())) {
                        feed(tenantId, SOURCE_SALES, order.orderId(), ReportIngestService.ORDER_COMPLETED, "Order:" + order.orderId(), order);
                        addedOrders++;
                    }
                }
                if (page + 1 >= feed.totalPages()) {
                    break;
                }
            }
            for (int page = 0; page < MAX_PAGES; page++) {
                FeedPage<SucceededRefund> feed = payments.succeededSince(refundsSince, page);
                for (SucceededRefund refund : feed.items()) {
                    if (!tenantId.equals(refund.tenantId())) {
                        continue;
                    }
                    if (refund.refundedAt() != null && refund.refundedAt().isAfter(maxRefunded)) {
                        maxRefunded = refund.refundedAt();
                    }
                    if (!facts.refundExists(tenantId, refund.refundId())) {
                        feed(tenantId, SOURCE_PAYMENT, refund.refundId(), ReportIngestService.REFUND_SUCCEEDED, "Refund:" + refund.refundId(), refund);
                        addedRefunds++;
                    }
                }
                if (page + 1 >= feed.totalPages()) {
                    break;
                }
            }
            int unresolved = inbox.unresolvedCount(tenantId);
            boolean complete = unresolved == 0;
            Map<String, String> safe = new LinkedHashMap<>();
            safe.put("orders", maxCompleted.toString());
            safe.put("refunds", maxRefunded.toString());
            String status = complete ? "COMPLETED" : "PARTIAL";
            syncStates.finishRun(runId, status, complete ? toJson(safe) : null, addedOrders, addedRefunds, unresolved, null);
            syncStates.afterRun(tenantId, runId, complete ? "READY" : "PARTIAL", complete ? toJson(safe) : null, complete);
            return new RunSummary(runId, status, addedOrders, addedRefunds, unresolved);
        } catch (RuntimeException ex) {
            syncStates.finishRun(runId, "FAILED", null, addedOrders, addedRefunds, inbox.unresolvedCount(tenantId),
                    toJson(Map.of("message", String.valueOf(ex.getMessage()))));
            syncStates.afterRun(tenantId, runId, "ERROR", null, false);
            throw ex;
        }
    }

    /** Reconciled facts enter the inbox keyed by their business id, then go through the same apply path as events. */
    private void feed(UUID tenantId, String source, UUID eventId, String eventType, String reference, Object payload) {
        InboxService.Recorded recorded = inboxService.record(tenantId, source, eventId, eventType, 1, "RECONCILIATION", reference, toJson(payload));
        if (recorded.decision() != InboxService.Decision.CONFLICT) {
            processor.process(recorded.eventRowId());
        }
    }

    private Map<String, String> readCursors(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        return objectMapper.readValue(json, objectMapper.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, String.class));
    }

    private static Instant cursor(Map<String, String> cursors, String key) {
        String value = cursors.get(key);
        return value == null ? Instant.EPOCH : Instant.parse(value);
    }

    private String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }
}
