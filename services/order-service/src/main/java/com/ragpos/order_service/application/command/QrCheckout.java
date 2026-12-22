package com.ragpos.order_service.application.command;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Inventory;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * QR checkout (design 06 §2 step 5). One {@code operation_requests} row of type {@code QR_CHECKOUT} per QR attempt,
 * {@code request_key = <orderId>} for the first attempt and {@code <orderId>:<n>} afterwards, {@code result_data =
 * {payment_id, expires_at}} once Payment created the QR (the payment-state rule of OrderFeedQueries reads it).
 * <p>
 * A successful payment moves the order to PAID_PENDING_STOCK, commits the reservation and completes the order through
 * the existing cash completion step ({@link CompleteCashOrder.Store#complete}), which writes {@code OrderCompleted}
 * exactly once. Every step is idempotent so the callback, the status poll and the retry scheduler share one path.
 */
@Service
public class QrCheckout {

    private static final Logger log = LoggerFactory.getLogger(QrCheckout.class);

    private final Store store;
    private final CompleteCashOrder.Store completion;
    private final ObjectProvider<Inventory> inventory;
    private final ObjectProvider<ReservationGuard> guard;
    private final ObjectProvider<Payments> payments;

    public QrCheckout(Store store, CompleteCashOrder.Store completion, ObjectProvider<Inventory> inventory,
                      ObjectProvider<ReservationGuard> guard, ObjectProvider<Payments> payments) {
        this.store = store;
        this.completion = completion;
        this.inventory = inventory;
        this.guard = guard;
        this.payments = payments;
    }

    /** POST /api/orders/{id}/payments/qr. Same Idempotency-Key returns the same QR; a live QR is returned as is. */
    public QrPayment create(UUID tenantId, UUID actorId, UUID orderId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128
                || idempotencyKey.indexOf(0) >= 0) {
            throw DomainException.badRequest("IDEMPOTENCY_KEY_REQUIRED",
                    "Header Idempotency-Key là bắt buộc (tối đa 128 ký tự).");
        }
        String keyHash = sha256(idempotencyKey);
        for (int round = 0; round < 2; round++) {
            Begin begin = store.begin(tenantId, actorId, orderId, keyHash);
            Attempt attempt = begin.attempt();
            switch (begin.kind()) {
                case NEW, LIVE -> {
                    if (attempt.paymentId() == null) {
                        return drive(tenantId, actorId, orderId, begin, begin.kind() == Kind.NEW);
                    }
                    return settle(tenantId, orderId, attempt, requirePayments().get(tenantId, attempt.paymentId()));
                }
                case REPLAY -> {
                    if (attempt.paymentId() == null) {
                        throw DomainException.conflict("QR_PAYMENT_REFUSED", "Yêu cầu QR này đã bị từ chối.");
                    }
                    return settle(tenantId, orderId, attempt, requirePayments().get(tenantId, attempt.paymentId()));
                }
                case STALE -> {
                    QrPayment current = settle(tenantId, orderId, attempt,
                            requirePayments().get(tenantId, attempt.paymentId()));
                    if ("SUCCEEDED".equals(current.status())) {
                        throw DomainException.conflict("PAYMENT_ALREADY_COLLECTED", "Đơn hàng đã được thanh toán.");
                    }
                    if ("PENDING".equals(current.status())) {
                        throw DomainException.conflict("QR_PAYMENT_PENDING", "Đơn hàng đang có mã QR chờ thanh toán.");
                    }
                    // the stale QR is now FAILED: try once more to open a new attempt
                }
            }
        }
        throw DomainException.conflict("QR_PAYMENT_PENDING", "Đơn hàng đang có mã QR chờ thanh toán.");
    }

    /** GET /api/orders/{id}/payment-status: polls Payment for a pending QR and drives completion on success. */
    public QrStatus status(UUID tenantId, UUID actorId, boolean readAll, UUID orderId) {
        OrderState order = store.order(tenantId, orderId)
                .filter(found -> readAll || found.createdBy().equals(actorId))
                .orElseThrow(QrCheckout::orderNotFound);
        Optional<Attempt> latest = store.latest(tenantId, orderId);
        if (latest.isEmpty()) {
            return new QrStatus(orderId, order.status(), null, "NONE", null, null);
        }
        Attempt attempt = latest.get();
        QrPayment payment = null;
        Payments client = payments.getIfAvailable();
        if (attempt.paymentId() != null && client != null
                && ("PROCESSING".equals(attempt.status()) || "PAID_PENDING_STOCK".equals(order.status()))) {
            payment = client.get(tenantId, attempt.paymentId());
            apply(tenantId, orderId, payment.paymentId(), payment.status(), payment.paidAt());
        }
        OrderState after = store.order(tenantId, orderId).orElseThrow(QrCheckout::orderNotFound);
        Attempt current = store.latest(tenantId, orderId).orElse(attempt);
        String status = payment != null ? payment.status() : switch (current.status()) {
            case "SUCCEEDED" -> "SUCCEEDED";
            case "PROCESSING" -> "PENDING";
            default -> "FAILED";
        };
        return new QrStatus(orderId, after.status(), current.paymentId(), status,
                payment != null ? payment.expiresAt() : current.expiresAt(), payment != null ? payment.qrPayload() : null);
    }

    /** POST /api/orders/{id}/payments/qr/cancel: expires the pending QR at Payment and closes the attempt. */
    public QrStatus cancel(UUID tenantId, UUID actorId, UUID orderId) {
        return cancel(tenantId, actorId, orderId, false);
    }

    public QrStatus cancel(UUID tenantId, UUID actorId, UUID orderId, boolean canCancelOthers) {
        OrderState order = store.order(tenantId, orderId)
                .filter(found -> canCancelOthers || found.createdBy().equals(actorId))
                .orElseThrow(QrCheckout::orderNotFound);
        Attempt attempt = store.latest(tenantId, orderId)
                .orElseThrow(() -> DomainException.notFound("QR_PAYMENT_NOT_FOUND", "Đơn hàng chưa có mã QR."));
        if (!"PROCESSING".equals(attempt.status())) {
            return new QrStatus(orderId, order.status(), attempt.paymentId(),
                    "SUCCEEDED".equals(attempt.status()) ? "SUCCEEDED" : "FAILED", attempt.expiresAt(), null);
        }
        if (attempt.paymentId() == null) {
            throw DomainException.conflict("QR_PAYMENT_IN_PROGRESS",
                    "Mã QR đang được tạo. Gửi lại yêu cầu tạo QR để lấy kết quả rồi hủy.");
        }
        Payments client = requirePayments();
        QrPayment payment;
        try {
            payment = client.expire(tenantId, attempt.paymentId());
        } catch (Refused refused) {
            payment = client.get(tenantId, attempt.paymentId());
        }
        if (!attempt.paymentId().equals(payment.paymentId())) {
            throw new Conflict("Chưa xác minh được giao dịch QR.");
        }
        String outcome = apply(tenantId, orderId, payment.paymentId(), payment.status(), payment.paidAt());
        if ("SUCCEEDED".equals(payment.status())) {
            throw DomainException.conflict("PAYMENT_ALREADY_COLLECTED",
                    "Khách đã thanh toán QR, không thể hủy (" + outcome + ").");
        }
        OrderState after = store.order(tenantId, orderId).orElseThrow(QrCheckout::orderNotFound);
        return new QrStatus(orderId, after.status(), payment.paymentId(), payment.status(), payment.expiresAt(), null);
    }

    void prepareClosure(UUID tenant, UUID actor, UUID order, boolean expirePending) {
        var latest = store.latest(tenant, order);
        if (latest.isEmpty()) return;
        Attempt attempt = latest.get();
        if ("FAILED".equals(attempt.status())) {
            if (attempt.paymentId() == null) return; // definitive refusal before QR creation
            var current = requirePayments().get(tenant, attempt.paymentId());
            if (!attempt.paymentId().equals(current.paymentId())) throw new Conflict("Sai giao dịch QR.");
            if ("EXPIRED".equals(current.status()) || "FAILED".equals(current.status())) return;
            if ("SUCCEEDED".equals(current.status())) {
                apply(tenant, order, current.paymentId(), current.status(), current.paidAt());
            }
            throw new Conflict("Chưa xác nhận QR đã hết hiệu lực.");
        }
        if (!expirePending || !"PROCESSING".equals(latest.get().status())) {
            throw new Conflict("Kiểm tra thanh toán và hủy QR trước khi tiếp tục.");
        }
        var result = cancel(tenant, actor, order, true);
        if (!"EXPIRED".equals(result.status())) {
            throw new Conflict("Chưa xác nhận QR đã hết hiệu lực.");
        }
    }

    /**
     * Applies a final QR result (callback, poll or scheduler). Idempotent; returns the outcome:
     * COMPLETED, PAID_PENDING_STOCK, FAILED, PENDING, IGNORED or NEEDS_RECONCILIATION.
     */
    public String apply(UUID tenantId, UUID orderId, UUID paymentId, String status, Instant paidAt) {
        if (paymentId == null || status == null) {
            throw DomainException.badRequest("VALIDATION_ERROR", "paymentId và status là bắt buộc.");
        }
        Optional<Attempt> found = store.attemptForPayment(tenantId, orderId, paymentId);
        if (found.isEmpty()) {
            log.warn("QR result for an unknown payment ignored: tenant={} order={} payment={} status={}",
                    tenantId, orderId, paymentId, status);
            return "IGNORED";
        }
        Attempt attempt = found.get();
        switch (status) {
            case "PENDING" -> {
                store.touch(tenantId, attempt.operationId());
                return "PENDING";
            }
            case "FAILED", "EXPIRED" -> {
                store.markFailed(tenantId, orderId, attempt.operationId(), status);
                return "FAILED";
            }
            case "SUCCEEDED" -> {
                if (paidAt == null) {
                    throw DomainException.badRequest("PAYMENT_PROOF_REQUIRED", "Giao dịch cần có thời điểm thanh toán.");
                }
                Paid paid = store.recordPaid(tenantId, orderId, attempt.operationId(), paymentId, paidAt);
                return switch (paid.result()) {
                    case COMPLETED -> "COMPLETED";
                    case REJECTED -> {
                        Inventory stock = inventory.getIfAvailable();
                        if (stock != null) {
                            stock.alertLatePaymentIfReleased(tenantId, orderId, paid.reservationId(), paymentId, paidAt);
                        }
                        log.warn("QR payment succeeded but the order cannot accept it; needs reconciliation: "
                                + "tenant={} order={} payment={}", tenantId, orderId, paymentId);
                        yield "NEEDS_RECONCILIATION";
                    }
                    case PAID -> finishStock(tenantId, orderId, attempt.operationId(), paid);
                };
            }
            default -> throw DomainException.badRequest("UNSUPPORTED_STATUS", "Trạng thái thanh toán không hợp lệ.");
        }
    }

    /** Polls Payment for one pending QR attempt whose callback may have been lost, then applies the result. */
    public String reconcile(UUID tenantId, UUID orderId, UUID paymentId) {
        QrPayment payment = requirePayments().get(tenantId, paymentId);
        return apply(tenantId, orderId, payment.paymentId(), payment.status(), payment.paidAt());
    }

    /** Retries stock commit and completion for one order stuck in PAID_PENDING_STOCK after a QR payment. */
    public String retryPendingStock(UUID tenantId, UUID orderId) {
        return store.pendingStock(tenantId, orderId)
                .map(paid -> finishStock(tenantId, orderId, paid.operationId(), paid))
                .orElse("IGNORED");
    }

    private String finishStock(UUID tenantId, UUID orderId, UUID operationId, Paid paid) {
        Inventory stock = inventory.getIfAvailable();
        if (stock == null) {
            log.warn("Inventory is not configured; order {} stays PAID_PENDING_STOCK", orderId);
            return "PAID_PENDING_STOCK";
        }
        try {
            UUID stockOperation = stock.issue(tenantId, orderId, paid.reservationId(), operationId);
            completion.complete(tenantId, paid.actorId(), orderId, stockOperation);
            return "COMPLETED";
        } catch (Unavailable | Conflict failure) {
            log.warn("Order {} stays PAID_PENDING_STOCK (will retry): {}", orderId, failure.getMessage());
            return "PAID_PENDING_STOCK";
        }
    }

    private QrPayment drive(UUID tenantId, UUID actorId, UUID orderId, Begin begin, boolean fresh) {
        Attempt attempt = begin.attempt();
        ReservationGuard reservations = guard.getIfAvailable();
        Payments client = payments.getIfAvailable();
        if (reservations == null || client == null) {
            if (fresh) {
                store.markFailed(tenantId, orderId, attempt.operationId(), "NOT_CREATED");
            }
            throw DomainException.serviceUnavailable("QR_INTEGRATION_UNAVAILABLE",
                    "Chưa cấu hình kết nối Payment hoặc Inventory cho thanh toán QR.");
        }
        boolean guaranteed;
        try {
            guaranteed = reservations.guarantee(tenantId, orderId, begin.reservationId(), attempt.operationId());
        } catch (RuntimeException unavailable) {
            if (fresh) {
                store.markFailed(tenantId, orderId, attempt.operationId(), "NOT_CREATED");
            }
            throw DomainException.serviceUnavailable("INVENTORY_UNAVAILABLE", "Không xác nhận được giữ hàng.");
        }
        if (!guaranteed) {
            if (fresh) { // a re-driven attempt may already have a QR at Payment: keep it PROCESSING
                store.markFailed(tenantId, orderId, attempt.operationId(), "NOT_CREATED");
            }
            throw DomainException.conflict("RESERVATION_NOT_ACTIVE",
                    "Giữ hàng của đơn đã hết hạn hoặc đã giải phóng. Hủy đơn và tạo lại.");
        }
        QrPayment payment;
        try {
            payment = client.create(tenantId, actorId, orderId, begin.reservationId(), begin.total(), begin.currency(),
                    attempt.operationId());
        } catch (Refused refused) {
            store.markFailed(tenantId, orderId, attempt.operationId(), "NOT_CREATED");
            throw DomainException.conflict(refused.code() == null ? "QR_PAYMENT_REFUSED" : refused.code(),
                    "Payment từ chối tạo mã QR.");
        }
        store.recordCreated(tenantId, orderId, attempt.operationId(), payment.paymentId(), payment.expiresAt());
        if (!"PENDING".equals(payment.status())) {
            apply(tenantId, orderId, payment.paymentId(), payment.status(), payment.paidAt());
        }
        return payment;
    }

    private QrPayment settle(UUID tenantId, UUID orderId, Attempt attempt, QrPayment payment) {
        if (!"PENDING".equals(payment.status())) {
            apply(tenantId, orderId, payment.paymentId(), payment.status(), payment.paidAt());
        } else if (attempt.expiresAt() == null) {
            store.recordCreated(tenantId, orderId, attempt.operationId(), payment.paymentId(), payment.expiresAt());
        }
        return payment;
    }

    private Payments requirePayments() {
        Payments client = payments.getIfAvailable();
        if (client == null) {
            throw DomainException.serviceUnavailable("QR_INTEGRATION_UNAVAILABLE",
                    "Chưa cấu hình kết nối Payment cho thanh toán QR.");
        }
        return client;
    }

    private static DomainException orderNotFound() {
        return DomainException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Payment's /internal/qr-payments. {@link Refused} for a definitive 4xx; anything else is DomainException 503. */
    public interface Payments {
        QrPayment create(UUID tenantId, UUID actorId, UUID orderId, UUID reservationId, BigDecimal amount,
                         String currency, UUID operationId);

        QrPayment get(UUID tenantId, UUID paymentId);

        QrPayment expire(UUID tenantId, UUID paymentId);
    }

    /** Inventory guarantee: true = hold protected from expiry, false = hold no longer ACTIVE; else throws. */
    public interface ReservationGuard {
        boolean guarantee(UUID tenantId, UUID orderId, UUID reservationId, UUID operationId);
    }

    public interface Store {
        /** Locks the order row (same lock as cash checkout), validates it and returns the attempt to drive. */
        Begin begin(UUID tenantId, UUID actorId, UUID orderId, String keyHash);

        void recordCreated(UUID tenantId, UUID orderId, UUID operationId, UUID paymentId, Instant expiresAt);

        void markFailed(UUID tenantId, UUID orderId, UUID operationId, String paymentStatus);

        /** Bumps updated_at of a still-pending attempt so the reconciliation scan rotates. */
        void touch(UUID tenantId, UUID operationId);

        /** Attempt holding this payment, or the single PROCESSING attempt not yet linked to a payment. */
        Optional<Attempt> attemptForPayment(UUID tenantId, UUID orderId, UUID paymentId);

        Paid recordPaid(UUID tenantId, UUID orderId, UUID operationId, UUID paymentId, Instant paidAt);

        Optional<Paid> pendingStock(UUID tenantId, UUID orderId);

        Optional<Attempt> latest(UUID tenantId, UUID orderId);

        Optional<OrderState> order(UUID tenantId, UUID orderId);

        /** Orders in PAID_PENDING_STOCK whose payment came from a QR attempt (any tenant). */
        List<OrderRef> stuckPendingStock(int limit);

        /** PROCESSING QR attempts linked to a payment and not touched for {@code idleSeconds} (any tenant). */
        List<OrderRef> unsettled(int idleSeconds, int limit);
    }

    public enum Kind { NEW, LIVE, REPLAY, STALE }

    public enum PaidResult { PAID, COMPLETED, REJECTED }

    public record Begin(Kind kind, Attempt attempt, UUID reservationId, BigDecimal total, String currency) {
    }

    public record Attempt(UUID operationId, String status, UUID paymentId, Instant expiresAt) {
    }

    public record Paid(PaidResult result, UUID operationId, UUID reservationId, UUID actorId) {
    }

    public record OrderState(String status, UUID createdBy) {
    }

    public record OrderRef(UUID tenantId, UUID orderId, UUID paymentId) {
    }

    public record QrPayment(UUID paymentId, String status, String qrPayload, Instant expiresAt, Instant paidAt,
                            BigDecimal amount, String currency) {
    }

    public record QrStatus(UUID orderId, String orderStatus, UUID paymentId, String status, Instant expiresAt,
                           String qrPayload) {
    }

    /** Payment answered with a definitive 4xx (errorCode kept). */
    public static class Refused extends RuntimeException {
        private final String code;

        public Refused(String code) {
            super(code);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
