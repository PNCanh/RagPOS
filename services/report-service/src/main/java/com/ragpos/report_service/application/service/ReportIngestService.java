package com.ragpos.report_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.report_service.adapter.out.persistence.InboxRepository;
import com.ragpos.report_service.adapter.out.persistence.InboxRepository.InboxRow;
import com.ragpos.report_service.adapter.out.persistence.ReportFactRepository;
import com.ragpos.report_service.adapter.out.persistence.ReportFactRepository.OrderHead;
import com.ragpos.report_service.adapter.out.persistence.ReportFactRepository.SoldLine;
import com.ragpos.report_service.adapter.out.persistence.SyncStateRepository;
import com.ragpos.report_service.adapter.out.persistence.SyncStateRepository.SyncState;
import com.ragpos.report_service.application.port.out.SourceFeeds.CompletedOrder;
import com.ragpos.report_service.application.port.out.SourceFeeds.SucceededRefund;
import com.ragpos.report_service.application.port.out.TenantPort;
import com.ragpos.report_service.configuration.ReportProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * FR-REP01/02: turns one inbox row into facts and daily aggregates in a single transaction (SRS §5.2.8: inbox
 * status, facts, aggregates and data_version move together). A refund that arrives before its order waits
 * (WAITING_REFERENCE) and is applied right after the order lands.
 */
@Service
public class ReportIngestService {

    private static final Logger log = LoggerFactory.getLogger(ReportIngestService.class);
    public static final String ORDER_COMPLETED = "OrderCompleted";
    public static final String REFUND_SUCCEEDED = "RefundSucceeded";

    private final InboxRepository inbox;
    private final ReportFactRepository facts;
    private final SyncStateRepository syncStates;
    private final TenantPort tenants;
    private final ReportProperties properties;
    private final ObjectMapper objectMapper;

    public ReportIngestService(InboxRepository inbox, ReportFactRepository facts, SyncStateRepository syncStates, TenantPort tenants,
                               ReportProperties properties, ObjectMapper objectMapper) {
        this.inbox = inbox;
        this.facts = facts;
        this.syncStates = syncStates;
        this.tenants = tenants;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /** Applies the row; returns its resulting inbox status. Throws to let the caller mark the row FAILED. */
    @Transactional
    public String apply(UUID eventRowId) {
        InboxRow row = inbox.lockRow(eventRowId)
                .orElseThrow(() -> DomainException.notFound("INBOX_ROW_NOT_FOUND", "Không tìm thấy sự kiện trong inbox."));
        if ("APPLIED".equals(row.status()) || "CONFLICT".equals(row.status())) {
            return row.status();
        }
        SyncState state = ensureSyncState(row.tenantId());
        return switch (row.eventType()) {
            case ORDER_COMPLETED -> applyOrder(row, state);
            case REFUND_SUCCEEDED -> applyRefund(row, state);
            default -> {
                inbox.markFailed(row.eventRowId(), "Loại sự kiện không được hỗ trợ: " + row.eventType());
                yield "FAILED";
            }
        };
    }

    private String applyOrder(InboxRow row, SyncState state) {
        CompletedOrder order = read(row.payload(), CompletedOrder.class);
        if (order.orderId() == null || order.completedAt() == null || order.totalAmount() == null || order.currency() == null
                || order.paymentId() == null || order.stockOperationId() == null || order.items() == null) {
            inbox.markFailed(row.eventRowId(), "Payload OrderCompleted thiếu trường bắt buộc");
            return "FAILED";
        }
        if (facts.orderExists(row.tenantId(), order.orderId())) {
            inbox.markApplied(row.eventRowId()); // already known through the other channel
            return "APPLIED";
        }
        long version = syncStates.bumpVersion(row.tenantId());
        facts.insertOrder(order, row.eventRowId());
        LocalDate day = dayOf(order.completedAt(), state.timeZone());
        facts.addDailySales(row.tenantId(), day, state.timeZone(), order.currency(), order.totalAmount(), version);
        for (CompletedOrder.Item item : order.items()) {
            facts.addDailyProductSale(row.tenantId(), day, state.timeZone(), order.currency(), item.productId(), item.unitCode(),
                    item.quantity(), item.lineTotalAmount(), version);
        }
        inbox.markApplied(row.eventRowId());
        for (UUID waiting : inbox.waitingRefundsForOrder(row.tenantId(), order.orderId())) {
            InboxRow refundRow = inbox.lockRow(waiting).orElseThrow();
            applyRefund(refundRow, state);
        }
        return "APPLIED";
    }

    private String applyRefund(InboxRow row, SyncState state) {
        SucceededRefund refund = read(row.payload(), SucceededRefund.class);
        if (refund.refundId() == null || refund.orderId() == null || refund.refundedAt() == null || refund.amount() == null
                || refund.currency() == null) {
            inbox.markFailed(row.eventRowId(), "Payload RefundSucceeded thiếu trường bắt buộc");
            return "FAILED";
        }
        if (facts.refundExists(row.tenantId(), refund.refundId())) {
            inbox.markApplied(row.eventRowId());
            return "APPLIED";
        }
        OrderHead order = facts.lockOrder(row.tenantId(), refund.orderId()).orElse(null);
        if (order == null) {
            inbox.markWaitingReference(row.eventRowId(), "Chưa nhận đơn " + refund.orderId());
            return "WAITING_REFERENCE";
        }
        if (!order.currency().trim().equals(refund.currency().trim())) {
            inbox.markConflict(row.eventRowId(), "Tiền tệ hoàn khác tiền tệ đơn", row.payload());
            return "CONFLICT";
        }
        BigDecimal cumulative = facts.refundedSoFar(row.tenantId(), refund.orderId()).add(refund.amount());
        if (refund.amount().signum() <= 0 || cumulative.compareTo(order.totalAmount()) > 0) {
            inbox.markConflict(row.eventRowId(), "Tổng hoàn " + cumulative + " vượt tổng đơn " + order.totalAmount(), row.payload());
            return "CONFLICT";
        }
        Map<UUID, SoldLine> sold = facts.soldLines(row.tenantId(), refund.orderId());
        List<SucceededRefund.Item> allocated = new ArrayList<>();
        BigDecimal allocatedAmount = BigDecimal.ZERO;
        for (SucceededRefund.Item item : refund.items() == null ? List.<SucceededRefund.Item>of() : refund.items()) {
            if (item.allocatedAmount() == null || item.allocatedAmount().signum() <= 0) {
                continue;
            }
            if (!sold.containsKey(item.orderItemId())) {
                inbox.markConflict(row.eventRowId(), "Dòng hoàn trỏ tới dòng bán không có trong đơn: " + item.orderItemId(), row.payload());
                return "CONFLICT";
            }
            allocated.add(item);
            allocatedAmount = allocatedAmount.add(item.allocatedAmount());
        }
        if (allocatedAmount.compareTo(refund.amount()) > 0) {
            inbox.markConflict(row.eventRowId(), "Phân bổ theo dòng " + allocatedAmount + " vượt tiền hoàn " + refund.amount(), row.payload());
            return "CONFLICT";
        }
        long version = syncStates.bumpVersion(row.tenantId());
        facts.insertRefund(refund, allocated, allocatedAmount, row.eventRowId());
        LocalDate day = dayOf(refund.refundedAt(), state.timeZone());
        facts.addDailyRefund(row.tenantId(), day, state.timeZone(), refund.currency(), refund.amount(), version);
        for (SucceededRefund.Item item : allocated) {
            SoldLine line = sold.get(item.orderItemId());
            facts.addDailyProductRefund(row.tenantId(), day, state.timeZone(), refund.currency(), line.productId(), line.unitCode(),
                    item.returnedQuantity() == null ? BigDecimal.ZERO : item.returnedQuantity(), item.allocatedAmount(), version);
        }
        inbox.markApplied(row.eventRowId());
        return "APPLIED";
    }

    /** First event of a tenant: ask Auth for its time zone and currency, else fall back to the configured defaults. */
    private SyncState ensureSyncState(UUID tenantId) {
        return syncStates.lock(tenantId).orElseGet(() -> {
            TenantPort.TenantInfo info = tenants.find(tenantId).orElse(null);
            String timeZone = info == null || info.timeZone() == null || info.timeZone().isBlank() ? properties.getDefaultTimeZone() : info.timeZone();
            String currency = info == null || info.currency() == null || info.currency().isBlank() ? properties.getDefaultCurrency() : info.currency();
            if (info == null) {
                log.warn("Tenant {} unknown to Auth; reporting with defaults {} / {}", tenantId, timeZone, currency);
            }
            syncStates.insert(tenantId, timeZone, currency);
            return syncStates.lock(tenantId).orElseThrow();
        });
    }

    private static LocalDate dayOf(Instant instant, String timeZone) {
        return instant.atZone(ZoneId.of(timeZone)).toLocalDate();
    }

    private <T> T read(String payload, Class<T> type) {
        try {
            return objectMapper.readValue(payload, type);
        } catch (RuntimeException ex) {
            throw DomainException.badRequest("INVALID_EVENT_PAYLOAD", "Payload sự kiện không đọc được: " + ex.getMessage());
        }
    }
}
