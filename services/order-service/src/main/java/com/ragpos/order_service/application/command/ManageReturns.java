package com.ragpos.order_service.application.command;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.query.ReturnView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Returns (FR-POS11), ported from af5194d ReturnService. Money and goods settle independently: Payment answers the
 * refund, Inventory reports the goods via stock-received. A return is COMPLETED once both are back; the order is
 * RETURN_PROCESSING while a return is open, then PARTIALLY_RETURNED / RETURNED by the completed quantities.
 * <p>
 * Approval commits first (refund PENDING), then Payment is called outside the transaction with
 * {@code Idempotency-Key: return:{returnId}}. If Payment is unreachable the return stays APPROVED with refund PENDING;
 * {@link #retryRefund} (endpoint or scheduler) sends the identical request again.
 */
@Service
public class ManageReturns {

    public static final String OPERATION_CREATE = "RETURN_CREATE";
    static final int MAX_LINES = 200;
    static final int MAX_TEXT = 1000;

    private static final Logger log = LoggerFactory.getLogger(ManageReturns.class);

    private final Store store;
    private final ObjectProvider<Refunds> refunds;

    public ManageReturns(Store store, ObjectProvider<Refunds> refunds) {
        this.store = store;
        this.refunds = refunds;
    }

    public ReturnView create(UUID tenantId, UUID actorId, String idempotencyKey, UUID orderId, String reason,
                             List<Line> lines, String refundMethod) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.trim().length() > 128) {
            throw DomainException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Thiếu hoặc sai Idempotency-Key (tối đa 128 ký tự).");
        }
        if (orderId == null) {
            throw DomainException.badRequest("ORDER_REQUIRED", "Thiếu mã đơn hàng.");
        }
        String text = requireText(reason, "RETURN_REASON_REQUIRED", "Nhập lý do trả hàng.");
        if (lines == null || lines.isEmpty()) {
            throw DomainException.badRequest("RETURN_LINES_REQUIRED", "Chọn ít nhất một dòng hàng để trả.");
        }
        List<Line> checked = checkLines(lines, false);
        String method = refundMethod == null || refundMethod.isBlank() ? "CASH" : refundMethod.trim().toUpperCase();
        if (!method.equals("CASH") && !method.equals("TRANSFER")) {
            throw DomainException.badRequest("INVALID_REFUND_METHOD", "Phương thức hoàn tiền phải là CASH hoặc TRANSFER.");
        }
        return store.create(new Create(tenantId, actorId, idempotencyKey.trim(), orderId, text, checked, method));
    }

    /** Omit {@code lines} to approve exactly what was requested; lines left out of an override are approved at 0. */
    public ReturnView approve(UUID tenantId, UUID actorId, UUID returnId, List<Line> lines, String note) {
        List<Line> override = lines == null || lines.isEmpty() ? List.of() : checkLines(lines, true);
        ReturnView approved = store.approve(tenantId, actorId, returnId, override, optionalText(note));
        return sendRefund(tenantId, returnId, approved);
    }

    public ReturnView reject(UUID tenantId, UUID actorId, UUID returnId, String reason) {
        return store.reject(tenantId, actorId, returnId,
                requireText(reason, "REJECT_REASON_REQUIRED", "Nhập lý do từ chối."));
    }

    /** Re-sends a PENDING/FAILED refund with the same key and body; a settled refund is returned unchanged. */
    public ReturnView retryRefund(UUID tenantId, UUID returnId) {
        ReturnView current = get(tenantId, returnId);
        if ("SUCCEEDED".equals(current.refundStatus()) || "NONE".equals(current.refundStatus())) {
            return current;
        }
        if (!"APPROVED".equals(current.status())) {
            throw DomainException.conflict("REFUND_NOT_RETRYABLE", "Yêu cầu trả hàng chưa được duyệt.");
        }
        return sendRefund(tenantId, returnId, current);
    }

    public ReturnView get(UUID tenantId, UUID returnId) {
        return store.find(tenantId, returnId)
                .orElseThrow(() -> DomainException.notFound("RETURN_NOT_FOUND", "Không tìm thấy yêu cầu trả hàng."));
    }

    public ReturnView.Page list(UUID tenantId, UUID orderId, String status, Integer page, Integer size) {
        int pageNumber = page == null || page < 0 ? 0 : page;
        int pageSize = size == null || size <= 0 ? 20 : Math.min(size, 100);
        String filter = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        return store.list(tenantId, orderId, filter, pageNumber, pageSize);
    }

    /** Payment's asynchronous answer (future providers). Idempotent. */
    public ReturnView refundResult(UUID tenantId, UUID returnId, UUID refundId, String status, String sourceService) {
        String outcome = status == null ? "" : status.trim().toUpperCase();
        if (refundId == null || !(outcome.equals("SUCCEEDED") || outcome.equals("FAILED"))) {
            throw DomainException.badRequest("INVALID_REFUND_RESULT", "Cần refundId và trạng thái SUCCEEDED hoặc FAILED.");
        }
        return store.recordRefund(tenantId, returnId, refundId, outcome, null, sourceService);
    }

    /** Inventory: cumulative quantities received per return line; idempotent. Never calls Inventory back. */
    public ReturnView stockReceived(UUID tenantId, UUID returnId, List<Received> lines, UUID stockOperationId,
                                    String sourceService) {
        if (lines == null || lines.isEmpty()) {
            throw DomainException.badRequest("RECEIVED_LINES_REQUIRED", "Thiếu dòng đã nhận.");
        }
        Set<UUID> seen = new HashSet<>();
        for (Received line : lines) {
            if (line == null || line.returnItemId() == null || !seen.add(line.returnItemId())) {
                throw DomainException.badRequest("RETURN_ITEM_NOT_FOUND", "Dòng trả hàng thiếu hoặc bị trùng.");
            }
            if (line.receivedQuantity() == null || line.receivedQuantity().signum() < 0) {
                throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng đã nhận không hợp lệ.");
            }
        }
        return store.stockReceived(tenantId, returnId, lines, stockOperationId, sourceService);
    }

    /**
     * Refund share of one sold line: {@code lineTotal * quantity / sold}, HALF_UP to 2 decimals. The return that
     * brings the line's approved quantity up to what was sold takes the remainder, so all returns of a line add up
     * to its total exactly.
     */
    public static BigDecimal refundFor(BigDecimal lineTotal, BigDecimal sold, BigDecimal quantity,
                                       BigDecimal otherApprovedQuantity, BigDecimal otherApprovedAmount) {
        BigDecimal zero = BigDecimal.ZERO.setScale(MoneyMath.MONEY_SCALE);
        if (quantity.signum() == 0 || sold.signum() == 0) {
            return zero;
        }
        if (otherApprovedQuantity.add(quantity).compareTo(sold) >= 0) {
            return MoneyMath.money(lineTotal.subtract(otherApprovedAmount)).max(zero);
        }
        return MoneyMath.prorate(lineTotal, List.of(quantity, sold.subtract(quantity))).getFirst();
    }

    /** APPROVED until the money is back, PROCESSING until the goods are too, then COMPLETED. */
    public static String settle(String refundStatus, BigDecimal refundAmount, String stockStatus) {
        boolean money = "SUCCEEDED".equals(refundStatus) || ("NONE".equals(refundStatus) && refundAmount.signum() == 0);
        boolean goods = "RECEIVED".equals(stockStatus) || "NOT_REQUIRED".equals(stockStatus);
        return money && goods ? "COMPLETED" : money ? "PROCESSING" : "APPROVED";
    }

    private ReturnView sendRefund(UUID tenantId, UUID returnId, ReturnView current) {
        Optional<RefundCall> call = store.pendingRefund(tenantId, returnId);
        if (call.isEmpty()) {
            return current;
        }
        Refunds gateway = refunds.getIfAvailable();
        if (gateway == null) {
            log.warn("Refund for return {} stays PENDING: payment integration is not configured", returnId);
            return current;
        }
        RefundOutcome outcome = gateway.refund(call.get());
        return switch (outcome.kind()) {
            case ACCEPTED -> store.recordRefund(tenantId, returnId, outcome.refundId(), outcome.status(), null,
                    "payment-service");
            case REJECTED -> store.recordRefund(tenantId, returnId, null, "FAILED", outcome.errorCode(),
                    "payment-service").withRefundError(outcome.errorCode());
            case UNAVAILABLE -> {
                log.warn("Refund for return {} stays PENDING: {}", returnId, outcome.errorCode());
                yield current;
            }
        };
    }

    private static List<Line> checkLines(List<Line> lines, boolean allowZero) {
        if (lines.size() > MAX_LINES) {
            throw DomainException.badRequest("TOO_MANY_LINES", "Tối đa " + MAX_LINES + " dòng.");
        }
        Set<UUID> seen = new HashSet<>();
        List<Line> checked = new ArrayList<>();
        for (Line line : lines) {
            if (line == null || line.orderItemId() == null) {
                throw DomainException.badRequest("RETURN_ITEM_REQUIRED", "Thiếu dòng hàng.");
            }
            if (!seen.add(line.orderItemId())) {
                throw DomainException.badRequest("RETURN_ITEM_DUPLICATED", "Mỗi dòng hàng chỉ được chọn một lần.");
            }
            if (line.quantity() == null || line.quantity().signum() < 0 || (!allowZero && line.quantity().signum() == 0)
                    || line.quantity().stripTrailingZeros().scale() > MoneyMath.QUANTITY_MAX_SCALE) {
                throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng không hợp lệ.");
            }
            checked.add(line);
        }
        return checked;
    }

    private static String requireText(String value, String code, String message) {
        if (value == null || value.isBlank()) {
            throw DomainException.badRequest(code, message);
        }
        if (value.trim().length() > MAX_TEXT) {
            throw DomainException.badRequest("TEXT_TOO_LONG", "Tối đa " + MAX_TEXT + " ký tự.");
        }
        return value.trim();
    }

    private static String optionalText(String value) {
        return value == null || value.isBlank() ? null : requireText(value, "NOTE_INVALID", "Ghi chú không hợp lệ.");
    }

    public record Line(UUID orderItemId, BigDecimal quantity) {
    }

    public record Received(UUID returnItemId, BigDecimal receivedQuantity) {
    }

    public record Create(UUID tenantId, UUID actorId, String idempotencyKey, UUID orderId, String reason,
                         List<Line> lines, String refundMethod) {
    }

    /** Exactly what {@code POST payment /internal/refunds} receives; rebuilt from the database on every retry. */
    public record RefundCall(UUID tenantId, UUID actorId, UUID paymentId, UUID orderId, UUID returnId,
                             BigDecimal amount, String currency, String reason, List<RefundItem> items,
                             String refundMethod) {
    }

    public record RefundItem(UUID orderItemId, UUID returnItemId, UUID productId, BigDecimal returnedQuantity,
                             BigDecimal allocatedAmount) {
    }

    public record RefundOutcome(Kind kind, UUID refundId, String status, String errorCode) {
        public enum Kind { ACCEPTED, REJECTED, UNAVAILABLE }

        public static RefundOutcome accepted(UUID refundId, String status) {
            return new RefundOutcome(Kind.ACCEPTED, refundId, status, null);
        }

        public static RefundOutcome rejected(String errorCode) {
            return new RefundOutcome(Kind.REJECTED, null, null, errorCode);
        }

        public static RefundOutcome unavailable(String reason) {
            return new RefundOutcome(Kind.UNAVAILABLE, null, null, reason);
        }
    }

    /** Payment refunds; absent when no payment URL is configured (refunds then stay PENDING). */
    public interface Refunds {
        RefundOutcome refund(RefundCall call);
    }

    public interface Store {
        void discrepancy(UUID tenant, UUID eventId, ReturnView.Incident incident);
        ReturnView create(Create command);

        ReturnView approve(UUID tenantId, UUID actorId, UUID returnId, List<Line> override, String note);

        ReturnView reject(UUID tenantId, UUID actorId, UUID returnId, String reason);

        Optional<ReturnView> find(UUID tenantId, UUID returnId);

        ReturnView.Page list(UUID tenantId, UUID orderId, String status, int page, int size);

        /** Present while the return is APPROVED with a refund PENDING or FAILED and an amount above zero. */
        Optional<RefundCall> pendingRefund(UUID tenantId, UUID returnId);

        ReturnView recordRefund(UUID tenantId, UUID returnId, UUID refundId, String status, String errorCode,
                                String sourceService);

        ReturnView stockReceived(UUID tenantId, UUID returnId, List<Received> lines, UUID stockOperationId,
                                 String sourceService);

        /** Oldest APPROVED returns whose refund is PENDING without a refund id, across tenants. */
        List<PendingRefund> pendingRefunds(int limit, int minAgeSeconds);
    }

    public record PendingRefund(UUID tenantId, UUID returnId) {
    }
}
