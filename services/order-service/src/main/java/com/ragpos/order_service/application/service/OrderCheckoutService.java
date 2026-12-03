package com.ragpos.order_service.application.service;

import com.ragpos.common.outbox.OutboxPublisher;
import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderHistoryEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderItemEntity;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderHistoryRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderItemRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderRepository;
import com.ragpos.order_service.application.port.in.OrderCheckoutUseCase;
import com.ragpos.order_service.application.port.out.InventoryPort;
import com.ragpos.order_service.application.port.out.InventoryPort.CommitOutcome;
import com.ragpos.order_service.application.port.out.InventoryPort.ReservationLine;
import com.ragpos.order_service.application.port.out.InventoryPort.ReservationResult;
import com.ragpos.order_service.application.port.out.InventoryPort.ReservationSnapshot;
import com.ragpos.order_service.application.port.out.PaymentPort;
import com.ragpos.order_service.application.port.out.PaymentPort.PaymentRequest;
import com.ragpos.order_service.application.port.out.PaymentPort.PaymentSnapshot;
import com.ragpos.order_service.application.query.CheckoutView;
import com.ragpos.order_service.application.query.OrderView;
import com.ragpos.order_service.application.query.OrderViewAssembler;
import com.ragpos.order_service.domain.model.OrderStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Checkout: AWAITING_PAYMENT -> (paid) -> COMPLETED. Money first, then the SALE_OUT commit keyed by the order id; if
 * Inventory is down the order parks in PAID_PENDING_STOCK and the scheduler finishes it later. OrderCompleted goes to
 * the outbox in the same transaction as the status change.
 */
@Service
public class OrderCheckoutService implements OrderCheckoutUseCase {

    private static final Logger log = LoggerFactory.getLogger(OrderCheckoutService.class);
    private static final String PERMISSION_READ_ALL = "sales.order.read.all";
    public static final String EVENT_ORDER_COMPLETED = "OrderCompleted";

    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderHistoryRepository history;
    private final InventoryPort inventory;
    private final PaymentPort payments;
    private final OutboxPublisher outbox;
    private final OrderViewAssembler views;

    public OrderCheckoutService(OrderRepository orders, OrderItemRepository items, OrderHistoryRepository history,
                                InventoryPort inventory, PaymentPort payments, OutboxPublisher outbox, OrderViewAssembler views) {
        this.orders = orders;
        this.items = items;
        this.history = history;
        this.inventory = inventory;
        this.payments = payments;
        this.outbox = outbox;
        this.views = views;
    }

    @Override
    @Transactional
    public CheckoutView startPayment(AuthenticatedPrincipal actor, UUID orderId, String method, BigDecimal cashReceived) {
        OrderEntity order = requireOwned(actor, orderId);
        List<OrderItemEntity> lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId);
        switch (order.getStatus()) {
            case AWAITING_PAYMENT -> {
            }
            case PAID_PENDING_STOCK -> throw DomainException.conflict("ORDER_PAID", "Đơn đã thu tiền, đang chờ trừ kho.");
            case COMPLETED, RETURN_PROCESSING, PARTIALLY_RETURNED, RETURNED ->
                    throw DomainException.conflict("ORDER_COMPLETED", "Đơn đã hoàn tất.");
            case CANCELLED -> throw DomainException.conflict("ORDER_CANCELLED", "Đơn đã bị hủy.");
            default -> throw DomainException.conflict("ORDER_NOT_CONFIRMED", "Xác nhận đơn (giữ hàng) trước khi thu tiền.");
        }
        String normalizedMethod = method == null ? "" : method.trim().toUpperCase();
        if (!normalizedMethod.equals("CASH") && !normalizedMethod.equals("QR")) {
            throw DomainException.badRequest("INVALID_PAYMENT_METHOD", "Phương thức thanh toán phải là CASH hoặc QR.");
        }
        if (order.getTotalAmount().signum() <= 0) {
            throw DomainException.badRequest("ORDER_ZERO_TOTAL", "Đơn 0 đồng không thể thu tiền; giảm bớt giảm giá.");
        }
        if (order.getReservationId() != null) {
            Optional<ReservationSnapshot> hold = inventory.find(order.getTenantId(), actor.userId(), order.getReservationId());
            if (hold.isPresent() && !hold.get().isActive()) {
                throw DomainException.conflict("RESERVATION_EXPIRED",
                        "Hết hạn giữ hàng (" + hold.get().status() + "). Bấm \"Quay lại sửa\" rồi xác nhận lại đơn.");
            }
        }
        PaymentSnapshot payment;
        try {
            payment = payments.create(order.getTenantId(), actor.userId(),
                    new PaymentRequest(orderId, normalizedMethod, order.getTotalAmount(), order.getCurrency(), cashReceived),
                    orderId + ":" + UUID.randomUUID());
        } catch (DomainException ex) {
            if (!"PAYMENT_ALREADY_COLLECTED".equals(ex.getErrorCode())) {
                throw ex;
            }
            // A retried cash request after a lost answer: pick up the collection that already succeeded.
            payment = payments.latestForOrder(order.getTenantId(), actor.userId(), orderId).filter(PaymentSnapshot::isCollected)
                    .orElseThrow(() -> ex);
        }
        OrderStatus before = order.getStatus();
        order.setPaymentId(payment.paymentId());
        orders.saveAndFlush(order);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("paymentId", payment.paymentId().toString());
        details.put("method", payment.method());
        details.put("amount", payment.amount() == null ? null : payment.amount().toPlainString());
        history.save(OrderHistoryEntity.of(order, "PAYMENT_STARTED", before, actor.userId(), details));
        if (payment.isCollected()) {
            applyCollected(order, lines, payment, actor.userId());
        }
        return new CheckoutView(views.view(order, lines), payment);
    }

    @Override
    @Transactional
    public CheckoutView paymentStatus(AuthenticatedPrincipal actor, UUID orderId) {
        OrderEntity order = requireOwned(actor, orderId);
        List<OrderItemEntity> lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId);
        PaymentSnapshot payment = order.getPaymentId() == null ? null
                : payments.find(order.getTenantId(), actor.userId(), order.getPaymentId()).orElse(null);
        if (payment != null && payment.isCollected() && order.getStatus() == OrderStatus.AWAITING_PAYMENT) {
            applyCollected(order, lines, payment, actor.userId());
        } else if (order.getStatus() == OrderStatus.PAID_PENDING_STOCK) {
            completeWithStock(order, lines, actor.userId());
        }
        return new CheckoutView(views.view(order, lines), payment);
    }

    @Override
    @Transactional
    public OrderView applyPaymentResult(UUID tenantId, UUID orderId, UUID paymentId, String status) {
        OrderEntity order = orders.lockByTenantIdAndOrderId(tenantId, orderId)
                .orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        List<OrderItemEntity> lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(tenantId, orderId);
        String normalized = status == null ? "" : status.trim().toUpperCase();
        switch (normalized) {
            case "SUCCEEDED" -> {
                if (order.getStatus() == OrderStatus.AWAITING_PAYMENT) {
                    // Never trust the caller alone: the money must be visible on Payment's side.
                    PaymentSnapshot payment = payments.find(tenantId, null, paymentId)
                            .filter(p -> p.isCollected() && orderId.equals(p.orderId()))
                            .orElseThrow(() -> DomainException.conflict("PAYMENT_NOT_COLLECTED",
                                    "Payment chưa ghi nhận giao dịch này là đã thu."));
                    applyCollected(order, lines, payment, null);
                } else if (order.getStatus() == OrderStatus.PAID_PENDING_STOCK) {
                    completeWithStock(order, lines, null);
                }
            }
            case "FAILED", "EXPIRED" -> {
                if (order.getStatus() == OrderStatus.AWAITING_PAYMENT && paymentId != null && paymentId.equals(order.getPaymentId())) {
                    Map<String, Object> details = new HashMap<>();
                    details.put("paymentId", paymentId.toString());
                    details.put("paymentStatus", normalized);
                    history.save(OrderHistoryEntity.of(order, "PAYMENT_FAILED", order.getStatus(), null, details));
                }
            }
            default -> throw DomainException.badRequest("INVALID_PAYMENT_STATUS", "status phải là SUCCEEDED, FAILED hoặc EXPIRED.");
        }
        return views.view(order, lines);
    }

    @Override
    @Transactional
    public boolean retryStock(UUID tenantId, UUID orderId) {
        OrderEntity order = orders.lockByTenantIdAndOrderId(tenantId, orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.PAID_PENDING_STOCK) {
            return false;
        }
        List<OrderItemEntity> lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(tenantId, orderId);
        completeWithStock(order, lines, null);
        return order.getStatus() == OrderStatus.COMPLETED;
    }

    private void applyCollected(OrderEntity order, List<OrderItemEntity> lines, PaymentSnapshot payment, UUID actorUserId) {
        OrderStatus before = order.getStatus();
        order.setPaymentId(payment.paymentId());
        order.setPaidAt(payment.paidAt() == null ? Instant.now() : payment.paidAt());
        orders.saveAndFlush(order);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("paymentId", payment.paymentId().toString());
        details.put("method", payment.method());
        details.put("amount", payment.amount() == null ? null : payment.amount().toPlainString());
        history.save(OrderHistoryEntity.of(order, "PAID", before, actorUserId, details));
        completeWithStock(order, lines, actorUserId);
    }

    /** Commit the hold (re-reserving first if it lapsed); on any Inventory failure park the order as PAID_PENDING_STOCK. */
    private void completeWithStock(OrderEntity order, List<OrderItemEntity> lines, UUID actorUserId) {
        UUID tenantId = order.getTenantId();
        try {
            CommitOutcome outcome;
            try {
                if (order.getReservationId() == null) {
                    throw DomainException.conflict("RESERVATION_NOT_ACTIVE", "Đơn không còn phiếu giữ hàng.");
                }
                outcome = inventory.commit(tenantId, actorUserId, order.getReservationId(), order.getOrderId());
            } catch (DomainException ex) {
                if (!"RESERVATION_NOT_ACTIVE".equals(ex.getErrorCode())) {
                    throw ex;
                }
                ReservationResult hold = inventory.reserve(tenantId, actorUserId, order.getOrderId(),
                        lines.stream().map(l -> new ReservationLine(l.getOrderItemId(), l.getProductId(), l.getQuantity())).toList());
                order.setReservationId(hold.reservationId());
                outcome = inventory.commit(tenantId, actorUserId, hold.reservationId(), order.getOrderId());
            }
            OrderStatus before = order.getStatus();
            Instant now = Instant.now();
            order.setStockOperationId(outcome.stockOperationId());
            order.setCompletedAt(now);
            order.setStatus(OrderStatus.COMPLETED);
            orders.saveAndFlush(order);
            Map<String, Object> details = new HashMap<>();
            details.put("stockOperationId", outcome.stockOperationId().toString());
            details.put("reservationId", order.getReservationId().toString());
            history.save(OrderHistoryEntity.of(order, "COMPLETE", before, actorUserId, details));
            outbox.publish(tenantId, EVENT_ORDER_COMPLETED, 1, "Order", order.getOrderId(), completedPayload(order, lines));
        } catch (DomainException ex) {
            log.warn("Order {} paid but stock not deducted: {} {}", order.getOrderId(), ex.getErrorCode(), ex.getMessage());
            if (order.getStatus() != OrderStatus.PAID_PENDING_STOCK) {
                OrderStatus before = order.getStatus();
                order.setStatus(OrderStatus.PAID_PENDING_STOCK);
                orders.saveAndFlush(order);
                Map<String, Object> details = new HashMap<>();
                details.put("errorCode", ex.getErrorCode());
                details.put("message", ex.getMessage());
                history.save(OrderHistoryEntity.of(order, "STOCK_PENDING", before, actorUserId, details));
            }
        }
    }

    private static Map<String, Object> completedPayload(OrderEntity order, List<OrderItemEntity> lines) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", order.getTenantId());
        payload.put("orderId", order.getOrderId());
        payload.put("orderNumber", order.getOrderNumber());
        payload.put("customerId", order.getCustomerId());
        payload.put("createdBy", order.getCreatedBy());
        payload.put("completedAt", order.getCompletedAt());
        payload.put("paidAt", order.getPaidAt());
        payload.put("currency", order.getCurrency());
        payload.put("grossAmount", order.getGrossAmount());
        payload.put("discountAmount", order.getDiscountAmount());
        payload.put("totalAmount", order.getTotalAmount());
        payload.put("paymentId", order.getPaymentId());
        payload.put("stockOperationId", order.getStockOperationId());
        List<Map<String, Object>> itemPayloads = new ArrayList<>();
        for (OrderItemEntity l : lines) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("orderItemId", l.getOrderItemId());
            item.put("productId", l.getProductId());
            item.put("sku", l.getSkuSnapshot());
            item.put("productName", l.getProductNameSnapshot());
            item.put("unitCode", l.getUnitSnapshot());
            item.put("quantity", l.getQuantity());
            item.put("unitPrice", l.getUnitPrice());
            item.put("grossLineAmount", l.getGrossLineAmount());
            item.put("lineDiscountAmount", l.getLineDiscountAmount());
            item.put("lineTotalAmount", l.getLineTotalAmount());
            itemPayloads.add(item);
        }
        payload.put("items", itemPayloads);
        return payload;
    }

    private OrderEntity requireOwned(AuthenticatedPrincipal actor, UUID orderId) {
        OrderEntity order = orders.lockByTenantIdAndOrderId(actor.requireTenantId(), orderId)
                .orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        if (!order.getCreatedBy().equals(actor.userId()) && !actor.hasPermission(PERMISSION_READ_ALL)) {
            throw DomainException.forbidden("ORDER_FORBIDDEN", "Bạn chỉ thao tác được trên đơn hàng do mình tạo.");
        }
        return order;
    }
}
