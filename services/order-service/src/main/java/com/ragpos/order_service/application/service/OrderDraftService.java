package com.ragpos.order_service.application.service;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderHistoryEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderItemEntity;
import com.ragpos.order_service.adapter.out.persistence.repository.DiscountPolicyRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderHistoryRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderItemRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderRepository;
import com.ragpos.order_service.application.port.in.OrderDraftUseCase;
import com.ragpos.order_service.application.port.out.CustomerPort;
import com.ragpos.order_service.application.port.out.ProductPort;
import com.ragpos.order_service.application.port.out.ProductPort.ProductSnapshot;
import com.ragpos.order_service.application.query.OrderView;
import com.ragpos.order_service.application.query.PageResult;
import com.ragpos.order_service.domain.model.DiscountType;
import com.ragpos.order_service.domain.model.OrderStatus;
import com.ragpos.order_service.domain.service.OrderTotals;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class OrderDraftService implements OrderDraftUseCase {

    private static final String PERMISSION_READ_ALL = "sales.order.read.all";
    private static final ZoneId ORDER_NUMBER_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderHistoryRepository history;
    private final DiscountPolicyRepository policies;
    private final ProductPort products;
    private final CustomerPort customers;
    private final IdempotencyService idempotency;

    public OrderDraftService(OrderRepository orders, OrderItemRepository items, OrderHistoryRepository history,
                             DiscountPolicyRepository policies, ProductPort products, CustomerPort customers,
                             IdempotencyService idempotency) {
        this.orders = orders;
        this.items = items;
        this.history = history;
        this.policies = policies;
        this.products = products;
        this.customers = customers;
        this.idempotency = idempotency;
    }

    public record CreatedOrder(UUID orderId) {
    }

    @Override
    @Transactional
    public OrderView createDraft(AuthenticatedPrincipal actor, String idempotencyKey) {
        UUID tenantId = actor.requireTenantId();
        String key = idempotencyKey == null || idempotencyKey.isBlank() ? UUID.randomUUID().toString() : idempotencyKey.trim();
        IdempotentRequest request = new IdempotentRequest(tenantId, "ORDER_CREATE", key,
                idempotency.hash(actor.userId(), Map.of("action", "createDraft")), actor.userId(), null);
        CreatedOrder created = idempotency.execute(request, CreatedOrder.class, operationId -> {
            OrderEntity order = new OrderEntity();
            order.setOrderId(UUID.randomUUID());
            order.setTenantId(tenantId);
            order.setCreatedBy(actor.userId());
            order.setStatus(OrderStatus.DRAFT);
            order.setOrderNumber(nextOrderNumber(tenantId));
            orders.saveAndFlush(order);
            history.save(OrderHistoryEntity.of(order, "CREATE", null, actor.userId(), Map.of("operationId", operationId.toString())));
            return new CreatedOrder(order.getOrderId());
        });
        return getOrder(actor, created.orderId());
    }

    @Override
    @Transactional(readOnly = true)
    public OrderView getOrder(AuthenticatedPrincipal actor, UUID orderId) {
        OrderEntity order = requireVisible(actor, orderId);
        return toView(order, items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<OrderView> listOrders(AuthenticatedPrincipal actor, OrderStatus status, int page, int size) {
        UUID tenantId = actor.requireTenantId();
        OrderStatus filter = status == null ? OrderStatus.DRAFT : status;
        PageRequest pageable = PageRequest.of(Math.max(page, 0), size <= 0 ? 20 : Math.min(size, 100), Sort.by("createdAt").descending());
        var result = actor.hasPermission(PERMISSION_READ_ALL)
                ? orders.findByTenantIdAndStatus(tenantId, filter, pageable)
                : orders.findByTenantIdAndCreatedByAndStatus(tenantId, actor.userId(), filter, pageable);
        return PageResult.from(result, o -> toView(o, items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(tenantId, o.getOrderId())));
    }

    @Override
    @Transactional
    public OrderView addItem(AuthenticatedPrincipal actor, UUID orderId, UUID productId, BigDecimal quantity) {
        OrderEntity order = requireEditableDraft(actor, orderId);
        ProductSnapshot product = products.findByIds(order.getTenantId(), actor.userId(), List.of(productId)).stream()
                .filter(p -> p.productId().equals(productId))
                .findFirst()
                .orElseThrow(() -> DomainException.badRequest("PRODUCT_NOT_FOUND", "Sản phẩm không tồn tại."));
        if (!product.isSellable()) {
            throw DomainException.badRequest("PRODUCT_DISCONTINUED", "Sản phẩm đã ngừng kinh doanh, không thể thêm vào đơn.");
        }
        BigDecimal qty = validQuantity(quantity, product.quantityScale());
        List<OrderItemEntity> lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId);
        OrderItemEntity line = lines.stream().filter(l -> l.getProductId().equals(productId)).findFirst().orElse(null);
        if (line != null) {
            // Same product again merges into the existing line (SRS 5.3.5.2 MVP rule).
            line.setQuantity(line.getQuantity().add(qty));
        } else {
            line = new OrderItemEntity();
            line.setOrderItemId(UUID.randomUUID());
            line.setTenantId(order.getTenantId());
            line.setOrderId(orderId);
            line.setProductId(productId);
            line.setSkuSnapshot(product.sku());
            line.setProductNameSnapshot(product.productName());
            line.setUnitSnapshot(product.unitCode());
            line.setQuantityScaleSnapshot((short) product.quantityScale());
            line.setUnitPrice(MoneyMath.money(product.sellingPrice()));
            line.setQuantity(qty);
            line.setGrossLineAmount(MoneyMath.lineAmount(qty, line.getUnitPrice()));
            lines.add(line);
        }
        OrderTotals.recalculate(order, lines, order.getDiscountAmount());
        items.saveAllAndFlush(lines);
        orders.saveAndFlush(order);
        history.save(OrderHistoryEntity.of(order, "ITEM_ADDED", order.getStatus(), actor.userId(),
                Map.of("productId", productId.toString(), "quantity", qty.toPlainString())));
        return toView(order, lines);
    }

    @Override
    @Transactional
    public OrderView updateItemQuantity(AuthenticatedPrincipal actor, UUID orderId, UUID orderItemId, BigDecimal quantity) {
        OrderEntity order = requireEditableDraft(actor, orderId);
        List<OrderItemEntity> lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId);
        OrderItemEntity line = lines.stream().filter(l -> l.getOrderItemId().equals(orderItemId)).findFirst()
                .orElseThrow(() -> DomainException.notFound("ORDER_ITEM_NOT_FOUND", "Không tìm thấy dòng hàng."));
        line.setQuantity(validQuantity(quantity, line.getQuantityScaleSnapshot()));
        OrderTotals.recalculate(order, lines, order.getDiscountAmount());
        items.saveAllAndFlush(lines);
        orders.saveAndFlush(order);
        history.save(OrderHistoryEntity.of(order, "ITEM_UPDATED", order.getStatus(), actor.userId(),
                Map.of("orderItemId", orderItemId.toString(), "quantity", line.getQuantity().toPlainString())));
        return toView(order, lines);
    }

    @Override
    @Transactional
    public OrderView removeItem(AuthenticatedPrincipal actor, UUID orderId, UUID orderItemId) {
        OrderEntity order = requireEditableDraft(actor, orderId);
        List<OrderItemEntity> lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId);
        OrderItemEntity line = lines.stream().filter(l -> l.getOrderItemId().equals(orderItemId)).findFirst()
                .orElseThrow(() -> DomainException.notFound("ORDER_ITEM_NOT_FOUND", "Không tìm thấy dòng hàng."));
        lines.remove(line);
        items.delete(line);
        OrderTotals.recalculate(order, lines, order.getDiscountAmount());
        items.saveAllAndFlush(lines);
        orders.saveAndFlush(order);
        history.save(OrderHistoryEntity.of(order, "ITEM_REMOVED", order.getStatus(), actor.userId(),
                Map.of("orderItemId", orderItemId.toString())));
        return toView(order, lines);
    }

    @Override
    @Transactional
    public OrderView applyDiscount(AuthenticatedPrincipal actor, UUID orderId, DiscountType type, BigDecimal value) {
        OrderEntity order = requireEditableDraft(actor, orderId);
        List<OrderItemEntity> lines = items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId);
        if (lines.isEmpty()) {
            throw DomainException.badRequest("ORDER_EMPTY", "Đơn chưa có sản phẩm để áp dụng giảm giá.");
        }
        if (value == null || value.signum() < 0) {
            throw DomainException.badRequest("INVALID_DISCOUNT", "Giá trị giảm giá không hợp lệ.");
        }
        OrderTotals.recalculate(order, lines, BigDecimal.ZERO);
        BigDecimal gross = order.getGrossAmount();
        BigDecimal amount = type == DiscountType.PERCENT
                ? MoneyMath.money(gross.multiply(value).divide(new BigDecimal("100"), 10, RoundingMode.HALF_UP))
                : MoneyMath.money(value);
        if (type == DiscountType.PERCENT && value.compareTo(new BigDecimal("100")) > 0) {
            throw DomainException.badRequest("INVALID_DISCOUNT", "Tỷ lệ giảm không vượt quá 100%.");
        }
        if (amount.compareTo(gross) > 0) {
            throw DomainException.badRequest("DISCOUNT_EXCEEDS_GROSS", "Giảm giá không được vượt tiền hàng.");
        }
        enforcePolicy(order.getTenantId(), gross, amount);
        OrderTotals.recalculate(order, lines, amount);
        items.saveAllAndFlush(lines);
        orders.saveAndFlush(order);
        Map<String, Object> details = new HashMap<>();
        details.put("type", type.name());
        details.put("value", value.toPlainString());
        details.put("discountAmount", amount.toPlainString());
        history.save(OrderHistoryEntity.of(order, "DISCOUNT_APPLIED", order.getStatus(), actor.userId(), details));
        return toView(order, lines);
    }

    @Override
    @Transactional
    public OrderView setCustomer(AuthenticatedPrincipal actor, UUID orderId, UUID customerId) {
        OrderEntity order = requireEditableDraft(actor, orderId);
        if (customerId != null) {
            customers.findById(order.getTenantId(), actor.userId(), customerId)
                    .orElseThrow(() -> DomainException.badRequest("CUSTOMER_NOT_FOUND", "Không tìm thấy hồ sơ khách hàng."));
        }
        order.setCustomerId(customerId);
        orders.saveAndFlush(order);
        history.save(OrderHistoryEntity.of(order, "CUSTOMER_SET", order.getStatus(), actor.userId(),
                Map.of("customerId", customerId == null ? "" : customerId.toString())));
        return toView(order, items.findByTenantIdAndOrderIdOrderByCreatedAtAsc(order.getTenantId(), orderId));
    }

    private void enforcePolicy(UUID tenantId, BigDecimal gross, BigDecimal amount) {
        if (amount.signum() == 0) {
            return;
        }
        var policy = policies.findById(tenantId)
                .orElseThrow(() -> DomainException.forbidden("DISCOUNT_NOT_ALLOWED", "Chủ hộ chưa thiết lập chính sách giảm giá."));
        BigDecimal percentCap = MoneyMath.money(gross.multiply(policy.getMaxPercent()).divide(new BigDecimal("100"), 10, RoundingMode.HALF_UP));
        if (amount.compareTo(percentCap) > 0) {
            throw DomainException.forbidden("DISCOUNT_EXCEEDS_POLICY",
                    "Giảm giá vượt mức cho phép (" + policy.getMaxPercent().stripTrailingZeros().toPlainString() + "% tiền hàng).");
        }
        if (policy.getMaxAmount() != null && amount.compareTo(policy.getMaxAmount()) > 0) {
            throw DomainException.forbidden("DISCOUNT_EXCEEDS_POLICY",
                    "Giảm giá vượt số tiền tối đa cho phép của hộ kinh doanh.");
        }
    }

    private OrderEntity requireVisible(AuthenticatedPrincipal actor, UUID orderId) {
        OrderEntity order = orders.findByTenantIdAndOrderId(actor.requireTenantId(), orderId)
                .orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        if (!actor.hasPermission(PERMISSION_READ_ALL) && !order.getCreatedBy().equals(actor.userId())) {
            throw DomainException.forbidden("ORDER_FORBIDDEN", "Bạn chỉ xem được đơn hàng do mình tạo.");
        }
        return order;
    }

    private OrderEntity requireEditableDraft(AuthenticatedPrincipal actor, UUID orderId) {
        OrderEntity order = orders.lockByTenantIdAndOrderId(actor.requireTenantId(), orderId)
                .orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        if (!order.getCreatedBy().equals(actor.userId()) && !actor.hasPermission(PERMISSION_READ_ALL)) {
            throw DomainException.forbidden("ORDER_FORBIDDEN", "Bạn chỉ sửa được đơn hàng do mình tạo.");
        }
        if (order.getStatus() != OrderStatus.DRAFT) {
            throw DomainException.conflict("ORDER_NOT_DRAFT", "Đơn đã xác nhận; không sửa trực tiếp chi tiết đơn.");
        }
        return order;
    }

    private static BigDecimal validQuantity(BigDecimal quantity, int scale) {
        if (quantity == null || quantity.signum() <= 0) {
            throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng phải lớn hơn 0.");
        }
        BigDecimal scaled = MoneyMath.quantity(quantity, scale);
        if (scaled.compareTo(quantity) != 0) {
            throw DomainException.badRequest("INVALID_QUANTITY",
                    "Số lượng vượt quá độ chính xác của đơn vị tính (" + scale + " chữ số thập phân).");
        }
        return scaled;
    }

    private String nextOrderNumber(UUID tenantId) {
        String prefix = "HD-" + LocalDate.now(ORDER_NUMBER_ZONE).format(DAY) + "-";
        long next = orders.countByTenantIdAndOrderNumberStartingWith(tenantId, prefix) + 1;
        return prefix + String.format("%04d", next);
    }

    static OrderView toView(OrderEntity o, List<OrderItemEntity> lines) {
        List<OrderView.OrderItemView> views = lines.stream().map(l -> new OrderView.OrderItemView(
                l.getOrderItemId(), l.getProductId(), l.getSkuSnapshot(), l.getProductNameSnapshot(), l.getUnitSnapshot(),
                l.getQuantityScaleSnapshot(), l.getQuantity(), l.getUnitPrice(), l.getGrossLineAmount(),
                l.getLineDiscountAmount(), l.getLineTotalAmount())).toList();
        return new OrderView(o.getOrderId(), o.getOrderNumber(), o.getStatus(), o.getCustomerId(), o.getCreatedBy(),
                o.getGrossAmount(), o.getDiscountAmount(), o.getTotalAmount(), o.getCurrency(), o.getPaymentId(),
                o.getReservationId(), o.getConfirmedAt(), o.getPaidAt(), o.getCompletedAt(), o.getCancelledAt(),
                o.getCancellationReason(), o.getCreatedAt(), o.getUpdatedAt(), views);
    }
}
