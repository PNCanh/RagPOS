package com.ragpos.order_service.application.service;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderHistoryEntity;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderHistoryRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderItemRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderSpecifications;
import com.ragpos.order_service.application.port.in.OrderHistoryUseCase;
import com.ragpos.order_service.application.port.out.InventoryPort;
import com.ragpos.order_service.application.port.out.PaymentPort;
import com.ragpos.order_service.application.port.out.PaymentPort.PaymentSnapshot;
import com.ragpos.order_service.application.query.CompletedOrderView;
import com.ragpos.order_service.application.query.OrderDetailView;
import com.ragpos.order_service.application.query.OrderSearchFilter;
import com.ragpos.order_service.application.query.OrderView;
import com.ragpos.order_service.application.query.OrderViewAssembler;
import com.ragpos.order_service.application.query.PageResult;
import com.ragpos.order_service.domain.model.OrderStatus;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class OrderHistoryService implements OrderHistoryUseCase {

    private static final String PERMISSION_READ_ALL = "sales.order.read.all";
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    /** Statuses whose sale counts for Report: completed, even if later (partly) returned. */
    private static final Set<OrderStatus> SOLD = EnumSet.of(OrderStatus.COMPLETED, OrderStatus.RETURN_PROCESSING,
            OrderStatus.PARTIALLY_RETURNED, OrderStatus.RETURNED);

    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderHistoryRepository history;
    private final InventoryPort inventory;
    private final PaymentPort payments;
    private final OrderViewAssembler views;

    public OrderHistoryService(OrderRepository orders, OrderItemRepository items, OrderHistoryRepository history,
                               InventoryPort inventory, PaymentPort payments, OrderViewAssembler views) {
        this.orders = orders;
        this.items = items;
        this.history = history;
        this.inventory = inventory;
        this.payments = payments;
        this.views = views;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<OrderView> search(AuthenticatedPrincipal actor, OrderSearchFilter filter) {
        UUID tenantId = actor.requireTenantId();
        if (filter.from() != null && filter.to() != null && filter.to().isBefore(filter.from())) {
            throw DomainException.badRequest("INVALID_DATE_RANGE", "Ngày kết thúc phải sau ngày bắt đầu.");
        }
        UUID createdBy = actor.hasPermission(PERMISSION_READ_ALL) ? filter.createdBy() : actor.userId();
        Instant from = filter.from() == null ? null : filter.from().atStartOfDay(BUSINESS_ZONE).toInstant();
        Instant to = filter.to() == null ? null : filter.to().plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant();
        PageRequest pageable = PageRequest.of(Math.max(filter.page(), 0), filter.size() <= 0 ? 20 : Math.min(filter.size(), 100),
                Sort.by("createdAt").descending());
        var page = orders.findAll(OrderSpecifications.search(tenantId, from, to, filter.status(), createdBy, filter.q(), filter.productId()), pageable);
        return PageResult.from(page, o -> views.view(o, items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(tenantId, o.getOrderId())));
    }

    @Override
    @Transactional(readOnly = true)
    public OrderDetailView detail(AuthenticatedPrincipal actor, UUID orderId) {
        OrderEntity order = requireVisible(actor, orderId, false);
        UUID tenantId = order.getTenantId();
        PaymentSnapshot payment = null;
        if (order.getPaymentId() != null) {
            try {
                payment = payments.find(tenantId, actor.userId(), order.getPaymentId()).orElse(null);
            } catch (DomainException ex) {
                payment = null; // Payment down: the order itself is still readable
            }
        }
        return new OrderDetailView(views.view(order, items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(tenantId, orderId)),
                history.findByTenantIdAndOrderIdOrderByOccurredAtAsc(tenantId, orderId).stream().map(OrderDetailView.HistoryEntry::of).toList(),
                payment);
    }

    @Override
    @Transactional
    public OrderView cancel(AuthenticatedPrincipal actor, UUID orderId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw DomainException.badRequest("CANCEL_REASON_REQUIRED", "Nhập lý do hủy đơn.");
        }
        OrderEntity order = requireVisible(actor, orderId, true);
        var lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId);
        switch (order.getStatus()) {
            case CANCELLED -> {
                return views.view(order, lines);
            }
            case DRAFT, AWAITING_PAYMENT -> {
            }
            case PAID_PENDING_STOCK, COMPLETED, RETURN_PROCESSING, PARTIALLY_RETURNED, RETURNED ->
                    throw DomainException.conflict("ORDER_PAID", "Đơn đã thu tiền; dùng luồng trả hàng thay vì hủy.");
        }
        UUID paymentId = order.getPaymentId();
        if (order.getStatus() == OrderStatus.AWAITING_PAYMENT) {
            Optional<PaymentSnapshot> payment = payments.latestForOrder(order.getTenantId(), actor.userId(), orderId);
            if (payment.isPresent() && payment.get().isCollected()) {
                throw DomainException.conflict("ORDER_PAID", "Đơn đã thu tiền; dùng luồng trả hàng thay vì hủy.");
            }
            if (payment.isPresent() && "PENDING".equals(payment.get().status())) {
                payments.expire(order.getTenantId(), actor.userId(), payment.get().paymentId());
                paymentId = payment.get().paymentId();
            }
            if (order.getReservationId() != null) {
                inventory.release(order.getTenantId(), actor.userId(), order.getReservationId(), "Hủy đơn: " + reason.trim());
            }
        }
        OrderStatus before = order.getStatus();
        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelledAt(Instant.now());
        order.setCancellationReason(reason.trim());
        orders.saveAndFlush(order);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reason", reason.trim());
        if (order.getReservationId() != null) {
            details.put("reservationId", order.getReservationId().toString());
        }
        if (paymentId != null) {
            details.put("paymentId", paymentId.toString());
        }
        history.save(OrderHistoryEntity.of(order, "CANCEL", before, actor.userId(), details));
        return views.view(order, lines);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<CompletedOrderView> completedSince(UUID tenantId, Instant since, int page, int size) {
        PageRequest pageable = PageRequest.of(Math.max(page, 0), size <= 0 ? 100 : Math.min(size, 500),
                Sort.by("completedAt").ascending().and(Sort.by("orderId").ascending()));
        var result = orders.findAll(OrderSpecifications.completedSince(tenantId, since, SOLD), pageable);
        return PageResult.from(result, o -> CompletedOrderView.of(o, items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(o.getTenantId(), o.getOrderId())));
    }

    private OrderEntity requireVisible(AuthenticatedPrincipal actor, UUID orderId, boolean lock) {
        UUID tenantId = actor.requireTenantId();
        OrderEntity order = (lock ? orders.lockByTenantIdAndOrderId(tenantId, orderId) : orders.findByTenantIdAndOrderId(tenantId, orderId))
                .orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        if (!actor.hasPermission(PERMISSION_READ_ALL) && !order.getCreatedBy().equals(actor.userId())) {
            throw DomainException.forbidden("ORDER_FORBIDDEN", "Bạn chỉ thao tác được trên đơn hàng do mình tạo.");
        }
        return order;
    }
}
