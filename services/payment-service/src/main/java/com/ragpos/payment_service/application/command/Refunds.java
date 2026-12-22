package com.ragpos.payment_service.application.command;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.application.query.RefundView;
import org.springframework.stereotype.Service;

/**
 * Money side of a return: one refund per approved return, never above what was collected. Refunds settle
 * synchronously (no QR provider is wired), so the refund is SUCCEEDED when the call returns and Sales needs no callback.
 * Transactions (payment row lock, idempotency, outbox) live in the {@link Store}.
 */
@Service
public class Refunds {

    private static final int MAX_PAGE_SIZE = 500;
    private static final int DEFAULT_PAGE_SIZE = 100;

    private final Store store;

    public Refunds(Store store) {
        this.store = store;
    }

    public RefundView create(UUID tenantId, UUID actorId, Request request, String idempotencyKey, String sourceService) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.trim().length() > 128) {
            throw DomainException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Thiếu hoặc sai Idempotency-Key (tối đa 128 ký tự).");
        }
        if (actorId == null) {
            throw DomainException.badRequest("ACTOR_REQUIRED", "Thiếu người yêu cầu hoàn tiền (X-Actor-User-Id).");
        }
        if (request == null || request.paymentId() == null || request.orderId() == null) {
            throw DomainException.badRequest("VALIDATION_ERROR", "Thiếu paymentId hoặc orderId.");
        }
        if (request.reason() == null || request.reason().isBlank()) {
            throw DomainException.badRequest("VALIDATION_ERROR", "Thiếu lý do hoàn tiền.");
        }
        BigDecimal amount = money(request.amount(), "INVALID_AMOUNT", "Số tiền hoàn");
        String currency = request.currency() == null || request.currency().isBlank() ? null
                : request.currency().trim().toUpperCase();
        if (currency != null && !currency.matches("[A-Z]{3}")) {
            throw DomainException.badRequest("INVALID_CURRENCY", "Mã tiền tệ phải gồm 3 chữ cái.");
        }
        List<Item> lines = request.items() == null ? List.of() : request.items();
        Set<UUID> seen = new HashSet<>();
        BigDecimal allocated = BigDecimal.ZERO;
        for (Item item : lines) {
            if (item == null || item.orderItemId() == null || item.productId() == null || !seen.add(item.orderItemId())) {
                throw DomainException.badRequest("INVALID_ALLOCATION", "Dòng hoàn tiền thiếu orderItemId/productId hoặc bị trùng.");
            }
            if (item.returnedQuantity() != null && (item.returnedQuantity().signum() < 0
                    || item.returnedQuantity().stripTrailingZeros().scale() > 3)) {
                throw DomainException.badRequest("INVALID_ALLOCATION", "Số lượng trả phải >= 0 và tối đa 3 chữ số thập phân.");
            }
            allocated = allocated.add(money(item.allocatedAmount(), "INVALID_ALLOCATION", "Số tiền phân bổ"));
        }
        if (allocated.compareTo(amount) > 0) {
            throw DomainException.badRequest("INVALID_ALLOCATION", "Tổng phân bổ theo dòng vượt số tiền hoàn.");
        }
        List<Line> normalized = lines.stream().map(i -> new Line(i.orderItemId(), i.returnItemId(), i.productId(),
                i.returnedQuantity() == null ? BigDecimal.ZERO : i.returnedQuantity(),
                i.allocatedAmount().setScale(2))).toList();
        String allocation = normalized.isEmpty() ? "NONE" : allocated.compareTo(amount) == 0 ? "COMPLETE" : "PARTIAL";
        String method = request.refundMethod() == null || request.refundMethod().isBlank() ? "CASH"
                : request.refundMethod().trim().toUpperCase();
        if (!method.equals("CASH") && !method.equals("TRANSFER")) {
            throw DomainException.badRequest("INVALID_REFUND_METHOD", "Phương thức hoàn tiền phải là CASH hoặc TRANSFER.");
        }
        return store.create(new Create(tenantId, actorId, request.paymentId(), request.orderId(), request.returnId(),
                amount, currency, request.reason().trim(), allocation, normalized, idempotencyKey.trim(),
                sourceService, method));
    }

    public RefundView get(UUID tenantId, UUID refundId) {
        return store.find(tenantId, refundId)
                .orElseThrow(() -> DomainException.notFound("REFUND_NOT_FOUND", "Không tìm thấy giao dịch hoàn tiền."));
    }

    /** Report's reconciliation feed: SUCCEEDED refunds of every tenant with refunded_at >= since, oldest first. */
    public Page succeededSince(Instant since, Integer page, Integer size) {
        int pageNumber = page == null || page < 0 ? 0 : page;
        int pageSize = size == null || size <= 0 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        return store.succeededSince(since == null ? Instant.EPOCH : since, pageNumber, pageSize);
    }

    private static BigDecimal money(BigDecimal value, String code, String label) {
        if (value == null || value.signum() <= 0 || value.stripTrailingZeros().scale() > 2
                || (long) value.precision() - value.scale() > 16) {
            throw DomainException.badRequest(code, label + " phải lớn hơn 0 và tối đa 2 chữ số thập phân.");
        }
        return value.setScale(2);
    }

    public interface Store {
        RefundView create(Create command);

        Optional<RefundView> find(UUID tenantId, UUID refundId);

        Page succeededSince(Instant since, int page, int size);
    }

    /** Body of {@code POST /internal/refunds}. {@code refundMethod} CASH or TRANSFER; null means CASH. */
    public record Request(UUID paymentId, UUID orderId, UUID returnId, BigDecimal amount, String currency,
                          String reason, List<Item> items, String refundMethod) {
        public Request(UUID paymentId, UUID orderId, UUID returnId, BigDecimal amount, String currency,
                       String reason, List<Item> items) {
            this(paymentId, orderId, returnId, amount, currency, reason, items, null);
        }
    }

    public record Item(UUID orderItemId, UUID returnItemId, UUID productId, BigDecimal returnedQuantity,
                       BigDecimal allocatedAmount) {
    }

    public record Line(UUID orderItemId, UUID returnItemId, UUID productId, BigDecimal returnedQuantity,
                       BigDecimal allocatedAmount) {
    }

    public record Create(UUID tenantId, UUID actorId, UUID paymentId, UUID orderId, UUID returnId, BigDecimal amount,
                         String currency, String reason, String allocationStatus, List<Line> lines,
                         String idempotencyKey, String sourceService, String refundMethod) {
    }

    /** Feed page: {@code {items, page, totalPages}} as read by report-service. */
    public record Page(List<RefundView> items, int page, int totalPages) {
    }
}
