package com.ragpos.order_service.application.service;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderHistoryEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderItemEntity;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderHistoryRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderItemRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderRepository;
import com.ragpos.order_service.application.port.in.OrderLifecycleUseCase;
import com.ragpos.order_service.application.port.out.InventoryPort;
import com.ragpos.order_service.application.port.out.InventoryPort.ReservationLine;
import com.ragpos.order_service.application.port.out.InventoryPort.ReservationResult;
import com.ragpos.order_service.application.port.out.PaymentPort;
import com.ragpos.order_service.application.port.out.PaymentPort.PaymentSnapshot;
import com.ragpos.order_service.application.query.OrderView;
import com.ragpos.order_service.application.query.OrderViewAssembler;
import com.ragpos.order_service.application.query.PaymentStateView;
import com.ragpos.order_service.domain.model.OrderStatus;
import com.ragpos.order_service.domain.service.OrderTotals;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class OrderLifecycleService implements OrderLifecycleUseCase {

    private static final String PERMISSION_READ_ALL = "sales.order.read.all";

    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderHistoryRepository history;
    private final InventoryPort inventory;
    private final PaymentPort payments;
    private final OrderViewAssembler views;

    public OrderLifecycleService(OrderRepository orders, OrderItemRepository items, OrderHistoryRepository history,
                                 InventoryPort inventory, PaymentPort payments, OrderViewAssembler views) {
        this.orders = orders;
        this.items = items;
        this.history = history;
        this.inventory = inventory;
        this.payments = payments;
        this.views = views;
    }

    /**
     * DRAFT -> AWAITING_PAYMENT. The reservation request key is the order id, so a retry after a timeout
     * gets the same hold back from Inventory instead of a second one; a confirmed order returns as-is.
     */
    @Override
    @Transactional
    public OrderView confirm(AuthenticatedPrincipal actor, UUID orderId, BigDecimal expectedTotal) {
        OrderEntity order = requireOwned(actor, orderId);
        List<OrderItemEntity> lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId);
        if (order.getStatus() == OrderStatus.AWAITING_PAYMENT) {
            return views.view(order, lines);
        }
        if (order.getStatus() != OrderStatus.DRAFT) {
            throw DomainException.conflict("ORDER_NOT_DRAFT", "Chỉ xác nhận được đơn nháp (hiện tại: " + order.getStatus() + ").");
        }
        if (lines.isEmpty()) {
            throw DomainException.badRequest("ORDER_EMPTY", "Đơn phải có ít nhất một sản phẩm.");
        }
        OrderTotals.recalculate(order, lines, order.getDiscountAmount());
        if (expectedTotal != null && expectedTotal.setScale(2, java.math.RoundingMode.HALF_UP).compareTo(order.getTotalAmount()) != 0) {
            throw DomainException.conflict("TOTAL_MISMATCH",
                    "Tổng tiền đã thay đổi (" + order.getTotalAmount().toPlainString() + "). Kiểm tra lại đơn trước khi xác nhận.");
        }
        ReservationResult hold = inventory.reserve(order.getTenantId(), actor.userId(), orderId,
                lines.stream().map(l -> new ReservationLine(l.getOrderItemId(), l.getProductId(), l.getQuantity())).toList());
        OrderStatus before = order.getStatus();
        order.setStatus(OrderStatus.AWAITING_PAYMENT);
        order.setConfirmedAt(Instant.now());
        order.setReservationId(hold.reservationId());
        items.saveAllAndFlush(lines);
        orders.saveAndFlush(order);
        Map<String, Object> details = new HashMap<>();
        details.put("reservationId", hold.reservationId().toString());
        details.put("expiresAt", hold.expiresAt() == null ? null : hold.expiresAt().toString());
        details.put("totalAmount", order.getTotalAmount().toPlainString());
        history.save(OrderHistoryEntity.of(order, OrderViewAssembler.ACTION_CONFIRM, before, actor.userId(), details));
        return views.view(order, lines);
    }

    /** AWAITING_PAYMENT -> DRAFT while no money was collected: the hold is released and lines become editable again. */
    @Override
    @Transactional
    public OrderView reopen(AuthenticatedPrincipal actor, UUID orderId) {
        OrderEntity order = requireOwned(actor, orderId);
        List<OrderItemEntity> lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId);
        if (order.getStatus() == OrderStatus.DRAFT) {
            return views.view(order, lines);
        }
        if (order.getStatus() != OrderStatus.AWAITING_PAYMENT) {
            throw DomainException.conflict("ORDER_NOT_REOPENABLE", "Chỉ mở lại được đơn đang chờ thanh toán.");
        }
        Optional<PaymentSnapshot> payment = latestPayment(order, actor.userId());
        if (payment.isPresent() && payment.get().isCollected()) {
            throw DomainException.conflict("PAYMENT_COLLECTED", "Đơn đã thu tiền; dùng luồng trả hàng thay vì sửa đơn.");
        }
        if (payment.isPresent() && "PENDING".equals(payment.get().status())) {
            throw DomainException.conflict("PAYMENT_PENDING", "Đang có mã QR chờ thanh toán; hủy mã QR trước khi sửa đơn.");
        }
        if (order.getReservationId() != null) {
            inventory.release(order.getTenantId(), actor.userId(), order.getReservationId(), "Thu ngân mở lại đơn để sửa");
        }
        OrderStatus before = order.getStatus();
        Map<String, Object> details = new HashMap<>();
        details.put("reservationId", order.getReservationId() == null ? null : order.getReservationId().toString());
        order.setStatus(OrderStatus.DRAFT);
        order.setReservationId(null);
        order.setConfirmedAt(null);
        orders.saveAndFlush(order);
        history.save(OrderHistoryEntity.of(order, "REOPEN", before, actor.userId(), details));
        return views.view(order, lines);
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentStateView paymentState(UUID tenantId, UUID actorUserId, UUID orderId) {
        OrderEntity order = orders.findByTenantIdAndOrderId(tenantId, orderId)
                .orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        Optional<PaymentSnapshot> payment = latestPayment(order, actorUserId);
        String state = payment.map(p -> switch (p.status()) {
            case "SUCCEEDED", "REFUND_PENDING", "REFUNDED" -> "SUCCEEDED";
            case "PENDING" -> "PENDING";
            case "FAILED" -> "FAILED";
            case "EXPIRED" -> "EXPIRED";
            default -> "NONE";
        }).orElse("NONE");
        return new PaymentStateView(orderId, order.getStatus(), payment.map(PaymentSnapshot::paymentId).orElse(order.getPaymentId()), state);
    }

    private Optional<PaymentSnapshot> latestPayment(OrderEntity order, UUID actorUserId) {
        if (order.getPaymentId() != null) {
            Optional<PaymentSnapshot> byId = payments.find(order.getTenantId(), actorUserId, order.getPaymentId());
            if (byId.isPresent()) {
                return byId;
            }
        }
        return payments.latestForOrder(order.getTenantId(), actorUserId, order.getOrderId());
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
