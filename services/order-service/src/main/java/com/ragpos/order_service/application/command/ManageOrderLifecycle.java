package com.ragpos.order_service.application.command;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class ManageOrderLifecycle {

    private final Store store;
    private final QrCheckout qr;
    private final ObjectProvider<Inventory> inventory;
    private final ObjectProvider<Payment> payment;
    private final ObjectProvider<EditDraftOrder.ProductCatalog> catalog;

    public ManageOrderLifecycle(Store store, QrCheckout qr, ObjectProvider<Inventory> inventory, ObjectProvider<Payment> payment,
                                ObjectProvider<EditDraftOrder.ProductCatalog> catalog) {
        this.store = store;
        this.qr = qr;
        this.inventory = inventory;
        this.payment = payment;
        this.catalog = catalog;
    }

    public void confirm(UUID tenantId, UUID actorId, UUID orderId) {
        // Check availability before recording a reservation attempt that would freeze editing.
        Inventory stock = inventory.getIfAvailable();
        Optional<ReservationAttempt> attempt = store.beginConfirmation(tenantId, actorId, orderId, stock != null);
        if (attempt.isEmpty()) {
            return;
        }
        ReservationAttempt request = attempt.get();
        Optional<UUID> reservation;
        try {
            reservation = stock.reserve(tenantId, orderId, request.operationId(), request.items());
        } catch (PriceChanged changed) {
            var products = catalog.getIfAvailable();
            List<PriceChange> updates = changed.lines().stream().map(line -> {
                Long version = null;
                if (products != null && line.productId() != null && line.currentSellingPrice() != null) {
                    try {
                        version = products.findActive(tenantId, line.productId())
                                .filter(product -> product.price().compareTo(line.currentSellingPrice()) == 0)
                                .map(EditDraftOrder.Product::version).orElse(null);
                    } catch (EditDraftOrder.CatalogUnavailable unavailable) {
                        // Inventory's quoted price is still available. The next reserve can verify it without a version.
                    }
                }
                return new PriceChange(line.orderItemId(), line.productId(), line.currentSellingPrice(),
                        line.currentProductStatus(), version);
            }).toList();
            store.repriceDraft(tenantId, actorId, orderId, request.operationId(), updates);
            throw changed;
        } catch (ReservationExpired | CountLocked rejected) {
            store.finishConfirmation(tenantId, actorId, orderId, request.operationId(), null);
            throw rejected;
        }
        store.finishConfirmation(tenantId, actorId, orderId, request.operationId(), reservation.orElse(null));
        if (reservation.isEmpty()) {
            throw new Conflict("Không giữ được hàng. Kiểm tra tồn kho và thông tin sản phẩm.");
        }
    }

    public void cancel(UUID tenantId, UUID actorId, UUID orderId, String reason) {
        if (reason == null || reason.isBlank() || reason.indexOf(0) >= 0) {
            throw new InvalidReason();
        }
        close(tenantId, actorId, orderId, reason.strip(), false);
    }

    public UUID revise(UUID tenantId, UUID actorId, UUID orderId) {
        return close(tenantId, actorId, orderId, "Sửa đơn", true);
    }

    private UUID close(UUID tenantId, UUID actorId, UUID orderId, String reason, boolean revise) {
        Closure closure = store.prepareCancellation(tenantId, actorId, orderId, reason, revise);
        if (closure.reservation() == null) return closure.draft();
        if (!closure.released()) {
            Inventory stock = inventory.getIfAvailable();
            Payment payments = payment.getIfAvailable();
            if (stock == null || payments == null) {
                throw new Unavailable("Chưa kết nối được kho hoặc thanh toán.");
            }
            qr.prepareClosure(tenantId, actorId, orderId, !revise);
            closure = store.claimClosure(tenantId, actorId, orderId, revise);
            if (closure.reservation() == null) return closure.draft();
            if (!closure.released()) {
                if (!payments.closeUnpaidOrder(tenantId, orderId, actorId)) {
                    throw new Conflict("Đơn đã thu tiền hoặc chưa rõ kết quả thanh toán.");
                }
                stock.release(tenantId, orderId, closure.reservation());
                store.recordRelease(tenantId, orderId);
            }
        }
        return store.finishCancellation(tenantId, actorId, orderId, closure.reservation(), reason, revise);
    }

    public record Closure(UUID reservation, UUID draft, boolean released) {}

    public interface Inventory {
        // Repeating an operation returns the same outcome. Empty means a definitive refusal with no stock held.
        Optional<UUID> reserve(UUID tenantId, UUID orderId, UUID operationId, List<StockItem> items);

        // Repeating a release for this reservation is safe. Return only after release is confirmed.
        void release(UUID tenantId, UUID orderId, UUID reservationId);

        // Return the confirmed stock operation. A retry of the same operation must return the same reference.
        UUID issue(UUID tenantId, UUID orderId, UUID reservationId, UUID operationId);

        void requirePayable(UUID tenantId, UUID orderId, UUID reservationId);

        void alertLatePaymentIfReleased(UUID tenantId, UUID orderId, UUID reservationId, UUID paymentId, Instant paidAt);
    }

    public interface Payment {
        // Empty only for a recorded refusal. Unknown and pending results must throw.
        Optional<CashPayment> lookupCash(UUID tenantId, UUID orderId, UUID operationId);

        // True means the order is unpaid and further payment attempts for it have been durably blocked.
        boolean closeUnpaidOrder(UUID tenantId, UUID orderId, UUID actorId);

        VerifyAndCloseUnpaid.Result verifyAndCloseUnpaid(UUID tenantId, UUID orderId);

        // Serialize new collections with closeUnpaidOrder. Verify the reservation before collecting.
        // Replay a recorded outcome even after the reservation expires. Empty means definitely not collected.
        Optional<CashPayment> collectCash(UUID tenantId, UUID orderId, UUID actorId, UUID reservationId,
                                          UUID operationId, BigDecimal amount, String currency, BigDecimal cashReceived);
    }

    public record CashPayment(UUID paymentId, Instant paidAt) {
        public CashPayment {
            java.util.Objects.requireNonNull(paymentId, "paymentId");
            java.util.Objects.requireNonNull(paidAt, "paidAt");
        }
    }

    public interface Store {
        Optional<ReservationAttempt> beginConfirmation(UUID tenantId, UUID actorId, UUID orderId,
                                                       boolean inventoryAvailable);
        void finishConfirmation(UUID tenantId, UUID actorId, UUID orderId, UUID operationId, UUID reservationId);
        void repriceDraft(UUID tenantId, UUID actorId, UUID orderId, UUID operationId, List<PriceChange> changes);
        Closure prepareCancellation(UUID tenantId, UUID actorId, UUID orderId, String reason, boolean revise);
        Closure claimClosure(UUID tenantId, UUID actorId, UUID orderId, boolean revise);
        void recordRelease(UUID tenantId, UUID orderId);
        UUID finishCancellation(UUID tenantId, UUID actorId, UUID orderId, UUID reservationId, String reason, boolean revise);
    }

    public record StockItem(UUID orderItemId, UUID productId, BigDecimal quantity, String unitCode, int quantityScale,
                            BigDecimal expectedUnitPrice, Long expectedProductVersion) {
    }

    public record PriceChange(UUID orderItemId, UUID productId, BigDecimal currentSellingPrice,
                              String currentProductStatus, Long currentProductVersion) {
    }

    public record ReservationAttempt(UUID operationId, List<StockItem> items) {
    }

    public static class NotFound extends RuntimeException {
    }

    public static class Conflict extends RuntimeException {
        public Conflict(String message) {
            super(message);
        }
    }

    public static class PaymentPending extends Conflict {
        public PaymentPending() {
            super("PAYMENT_PENDING");
        }
    }

    public static class PriceChanged extends Conflict {
        private final List<PriceChange> lines;

        public PriceChanged(List<PriceChange> lines) {
            super("Giá hoặc phiên bản sản phẩm đã thay đổi. Kiểm tra lại đơn trước khi xác nhận.");
            this.lines = lines;
        }

        public List<PriceChange> lines() {
            return lines;
        }
    }

    public record LockedLine(UUID productId, UUID orderItemId, String code) {}

    public static class CountLocked extends Conflict {
        private final List<LockedLine> lines;

        public CountLocked(List<LockedLine> lines) {
            super("Sản phẩm đang kiểm kê. Hãy bỏ dòng bị khóa hoặc đợi kết thúc kiểm kê.");
            this.lines = lines;
        }

        public List<LockedLine> lines() {
            return lines;
        }
    }

    public static class ReservationExpired extends Conflict {
        public ReservationExpired() {
            super("Giữ hàng hết hạn trong lúc xác nhận. Hãy xác nhận lại đơn.");
        }
    }

    public static class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }

    public static class InvalidReason extends RuntimeException {
    }
}
