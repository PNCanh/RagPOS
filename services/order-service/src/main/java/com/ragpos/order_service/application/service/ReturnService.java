package com.ragpos.order_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderHistoryEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderItemEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.ReturnItemEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.ReturnRequestEntity;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderHistoryRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderItemRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.OrderRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.ReturnItemRepository;
import com.ragpos.order_service.adapter.out.persistence.repository.ReturnRequestRepository;
import com.ragpos.order_service.application.port.in.ReturnUseCase;
import com.ragpos.order_service.application.port.out.PaymentPort;
import com.ragpos.order_service.application.port.out.PaymentPort.RefundLine;
import com.ragpos.order_service.application.port.out.PaymentPort.RefundRequest;
import com.ragpos.order_service.application.port.out.PaymentPort.RefundSnapshot;
import com.ragpos.order_service.application.query.PageResult;
import com.ragpos.order_service.application.query.ReturnView;
import com.ragpos.order_service.domain.model.OrderStatus;
import com.ragpos.order_service.domain.model.RefundStatus;
import com.ragpos.order_service.domain.model.ReturnStatus;
import com.ragpos.order_service.domain.model.StockReturnStatus;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * FR-POS11. Money and goods settle independently: Payment answers the refund (synchronously for cash/mock, else via
 * refund-result), Inventory reports the goods via stock-received. The order follows: RETURN_PROCESSING while a return
 * is open, PARTIALLY_RETURNED / RETURNED once every open return is COMPLETED.
 */
@Service
public class ReturnService implements ReturnUseCase {

    static final String ACTION_REQUESTED = "RETURN_REQUESTED";
    static final String ACTION_APPROVED = "RETURN_APPROVED";
    static final String ACTION_REJECTED = "RETURN_REJECTED";
    static final String ACTION_REFUND_RESULT = "RETURN_REFUND_RESULT";
    static final String ACTION_STOCK_RECEIVED = "RETURN_STOCK_RECEIVED";

    private static final Set<OrderStatus> RETURNABLE = EnumSet.of(OrderStatus.COMPLETED, OrderStatus.RETURN_PROCESSING,
            OrderStatus.PARTIALLY_RETURNED);
    private static final Set<ReturnStatus> OPEN = EnumSet.of(ReturnStatus.APPROVED, ReturnStatus.PROCESSING);

    private final OrderRepository orders;
    private final OrderItemRepository orderItems;
    private final OrderHistoryRepository history;
    private final ReturnRequestRepository returns;
    private final ReturnItemRepository returnItems;
    private final PaymentPort payments;

    public ReturnService(OrderRepository orders, OrderItemRepository orderItems, OrderHistoryRepository history,
                         ReturnRequestRepository returns, ReturnItemRepository returnItems, PaymentPort payments) {
        this.orders = orders;
        this.orderItems = orderItems;
        this.history = history;
        this.returns = returns;
        this.returnItems = returnItems;
        this.payments = payments;
    }

    @Override
    @Transactional
    public ReturnView create(AuthenticatedPrincipal actor, UUID orderId, String reason, List<ReturnLine> lines) {
        UUID tenantId = actor.requireTenantId();
        if (reason == null || reason.isBlank()) {
            throw DomainException.badRequest("RETURN_REASON_REQUIRED", "Nhập lý do trả hàng.");
        }
        if (lines == null || lines.isEmpty()) {
            throw DomainException.badRequest("RETURN_LINES_REQUIRED", "Chọn ít nhất một dòng hàng để trả.");
        }
        OrderEntity order = lockOrder(tenantId, orderId);
        if (!RETURNABLE.contains(order.getStatus())) {
            throw DomainException.conflict("ORDER_NOT_RETURNABLE", "Chỉ trả hàng cho đơn đã hoàn tất và chưa trả hết.");
        }
        Map<UUID, OrderItemEntity> sold = soldLines(tenantId, orderId);
        Map<UUID, BigDecimal> claimed = claimedQuantities(tenantId, orderId, null);

        ReturnRequestEntity request = new ReturnRequestEntity();
        request.setReturnId(UUID.randomUUID());
        request.setTenantId(tenantId);
        request.setOrderId(orderId);
        request.setReason(reason.trim());
        request.setRequestedBy(actor.userId());
        List<ReturnItemEntity> items = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        BigDecimal expected = BigDecimal.ZERO;
        for (ReturnLine line : lines) {
            OrderItemEntity soldLine = sold.get(line.orderItemId());
            if (soldLine == null) {
                throw DomainException.badRequest("RETURN_ITEM_NOT_IN_ORDER", "Dòng hàng không thuộc đơn này.");
            }
            if (!seen.add(line.orderItemId())) {
                throw DomainException.badRequest("RETURN_ITEM_DUPLICATED", "Mỗi dòng hàng chỉ được chọn một lần.");
            }
            BigDecimal quantity = normalizeQuantity(line.quantity(), soldLine);
            BigDecimal remaining = soldLine.getQuantity().subtract(claimed.getOrDefault(soldLine.getOrderItemId(), BigDecimal.ZERO));
            if (quantity.compareTo(remaining) > 0) {
                throw new DomainException(HttpStatus.CONFLICT, "RETURN_EXCEEDS_SOLD",
                        "Số lượng trả vượt số đã bán còn lại.",
                        Map.of(soldLine.getOrderItemId().toString(), soldLine.getProductNameSnapshot() + ": còn có thể trả "
                                + remaining.stripTrailingZeros().toPlainString()));
            }
            items.add(ReturnItemEntity.of(request, soldLine.getOrderItemId(), quantity));
            expected = expected.add(refundFor(soldLine, quantity));
        }
        request.setRefundAmount(expected);
        request = returns.saveAndFlush(request); // the managed copy carries the timestamps
        items = returnItems.saveAllAndFlush(items);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("returnId", request.getReturnId().toString());
        details.put("reason", request.getReason());
        details.put("refundAmount", expected);
        details.put("lines", items.size());
        history.save(OrderHistoryEntity.of(order, ACTION_REQUESTED, order.getStatus(), actor.userId(), details));
        return ReturnView.of(request, order, items, sold);
    }

    @Override
    @Transactional
    public ReturnView approve(AuthenticatedPrincipal actor, UUID returnId, List<ReturnLine> approvedLines, String note) {
        UUID tenantId = actor.requireTenantId();
        ReturnRequestEntity request = find(tenantId, returnId);
        OrderEntity order = lockOrder(tenantId, request.getOrderId());
        request = lockReturn(tenantId, returnId);
        if (request.getStatus() != ReturnStatus.REQUESTED) {
            throw DomainException.conflict("RETURN_ALREADY_DECIDED", "Yêu cầu trả hàng đã được xử lý.");
        }
        Map<UUID, OrderItemEntity> sold = soldLines(tenantId, order.getOrderId());
        List<ReturnItemEntity> items = returnItems.findByTenantIdAndReturnIdOrderByCreatedAtAsc(tenantId, returnId);
        Map<UUID, BigDecimal> approvedByLine = approvedQuantities(items, approvedLines, sold);
        Map<UUID, BigDecimal> othersApproved = claimedQuantities(tenantId, order.getOrderId(), returnId);

        BigDecimal total = BigDecimal.ZERO;
        BigDecimal totalQuantity = BigDecimal.ZERO;
        List<RefundLine> refundLines = new ArrayList<>();
        for (ReturnItemEntity item : items) {
            OrderItemEntity soldLine = sold.get(item.getOrderItemId());
            BigDecimal quantity = approvedByLine.getOrDefault(item.getOrderItemId(), BigDecimal.ZERO);
            BigDecimal remaining = soldLine.getQuantity().subtract(othersApproved.getOrDefault(item.getOrderItemId(), BigDecimal.ZERO));
            if (quantity.compareTo(remaining) > 0) {
                throw new DomainException(HttpStatus.CONFLICT, "RETURN_EXCEEDS_SOLD", "Số lượng duyệt vượt số đã bán còn lại.",
                        Map.of(item.getOrderItemId().toString(), soldLine.getProductNameSnapshot() + ": còn có thể trả "
                                + remaining.stripTrailingZeros().toPlainString()));
            }
            BigDecimal amount = refundFor(soldLine, quantity);
            item.setApprovedQuantity(quantity);
            item.setApprovedRefundAmount(amount);
            total = total.add(amount);
            totalQuantity = totalQuantity.add(quantity);
            if (quantity.signum() > 0 && amount.signum() > 0) {
                refundLines.add(new RefundLine(item.getOrderItemId(), item.getReturnItemId(), soldLine.getProductId(), quantity, amount));
            }
        }
        if (totalQuantity.signum() == 0) {
            throw DomainException.badRequest("RETURN_NOTHING_APPROVED", "Không duyệt dòng nào; hãy dùng Từ chối thay vì Duyệt.");
        }

        request.setStatus(ReturnStatus.APPROVED);
        request.setRefundAmount(total);
        request.setApprovedBy(actor.userId());
        request.setDecidedAt(Instant.now());
        request.setDecisionReason(note == null || note.isBlank() ? null : note.trim());
        request.setStockReturnStatus(StockReturnStatus.PENDING);
        if (total.signum() > 0) {
            if (order.getPaymentId() == null) {
                throw DomainException.conflict("ORDER_NOT_PAID", "Đơn không có giao dịch thu tiền để hoàn.");
            }
            RefundSnapshot refund = payments.refund(tenantId, actor.userId(), order.getPaymentId(),
                    new RefundRequest(returnId, total, order.getCurrency(), request.getReason(), refundLines));
            request.setRefundId(refund.refundId());
            request.setRefundStatus(parseRefundStatus(refund.status()));
        } else {
            request.setRefundStatus(RefundStatus.NONE); // nothing to refund (fully discounted lines)
        }
        if (moneySettled(request)) {
            items.forEach(i -> i.setRefundedQuantity(i.getApprovedQuantity()));
        }
        settle(request, items);
        returns.saveAndFlush(request);
        returnItems.saveAllAndFlush(items);
        OrderStatus before = order.getStatus();
        syncOrderStatus(order);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("returnId", returnId.toString());
        details.put("refundAmount", total);
        details.put("refundStatus", request.getRefundStatus().name());
        if (request.getRefundId() != null) {
            details.put("refundId", request.getRefundId().toString());
        }
        if (request.getDecisionReason() != null) {
            details.put("note", request.getDecisionReason());
        }
        history.save(OrderHistoryEntity.of(order, ACTION_APPROVED, before, actor.userId(), details));
        return ReturnView.of(request, order, items, sold);
    }

    @Override
    @Transactional
    public ReturnView reject(AuthenticatedPrincipal actor, UUID returnId, String reason) {
        UUID tenantId = actor.requireTenantId();
        if (reason == null || reason.isBlank()) {
            throw DomainException.badRequest("REJECT_REASON_REQUIRED", "Nhập lý do từ chối.");
        }
        ReturnRequestEntity request = find(tenantId, returnId);
        OrderEntity order = lockOrder(tenantId, request.getOrderId());
        request = lockReturn(tenantId, returnId);
        if (request.getStatus() != ReturnStatus.REQUESTED) {
            throw DomainException.conflict("RETURN_ALREADY_DECIDED", "Yêu cầu trả hàng đã được xử lý.");
        }
        request.setStatus(ReturnStatus.REJECTED);
        request.setApprovedBy(actor.userId());
        request.setDecidedAt(Instant.now());
        request.setDecisionReason(reason.trim());
        returns.saveAndFlush(request);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("returnId", returnId.toString());
        details.put("reason", reason.trim());
        history.save(OrderHistoryEntity.of(order, ACTION_REJECTED, order.getStatus(), actor.userId(), details));
        return view(request, order);
    }

    @Override
    @Transactional(readOnly = true)
    public ReturnView get(UUID tenantId, UUID returnId) {
        ReturnRequestEntity request = find(tenantId, returnId);
        return view(request, orders.findByTenantIdAndOrderId(tenantId, request.getOrderId()).orElseThrow());
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<ReturnView> list(UUID tenantId, ReturnFilter filter) {
        Specification<ReturnRequestEntity> spec = (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            where.add(cb.equal(root.get("tenantId"), tenantId));
            if (filter.orderId() != null) {
                where.add(cb.equal(root.get("orderId"), filter.orderId()));
            }
            if (filter.status() != null) {
                where.add(cb.equal(root.get("status"), filter.status()));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
        PageRequest pageable = PageRequest.of(Math.max(filter.page(), 0), filter.size() <= 0 ? 20 : Math.min(filter.size(), 100),
                Sort.by("createdAt").descending());
        var page = returns.findAll(spec, pageable);
        Map<UUID, OrderEntity> orderById = new HashMap<>();
        return PageResult.from(page, r -> view(r, orderById.computeIfAbsent(r.getOrderId(),
                id -> orders.findByTenantIdAndOrderId(tenantId, id).orElseThrow())));
    }

    @Override
    @Transactional
    public ReturnView applyRefundResult(UUID tenantId, UUID returnId, UUID refundId, String status) {
        RefundStatus outcome = parseRefundStatus(status);
        if (outcome != RefundStatus.SUCCEEDED && outcome != RefundStatus.FAILED) {
            throw DomainException.badRequest("INVALID_REFUND_STATUS", "Kết quả hoàn tiền phải là SUCCEEDED hoặc FAILED.");
        }
        ReturnRequestEntity request = find(tenantId, returnId);
        OrderEntity order = lockOrder(tenantId, request.getOrderId());
        request = lockReturn(tenantId, returnId);
        if (request.getStatus() == ReturnStatus.REQUESTED || request.getStatus() == ReturnStatus.REJECTED) {
            throw DomainException.conflict("RETURN_NOT_APPROVED", "Yêu cầu trả hàng chưa được duyệt.");
        }
        if (request.getRefundId() != null && !request.getRefundId().equals(refundId)) {
            throw DomainException.conflict("REFUND_MISMATCH", "Mã hoàn tiền không khớp với yêu cầu trả hàng.");
        }
        if (request.getRefundStatus() == RefundStatus.SUCCEEDED) {
            return view(request, order); // already settled; a replay changes nothing
        }
        List<ReturnItemEntity> items = returnItems.findByTenantIdAndReturnIdOrderByCreatedAtAsc(tenantId, returnId);
        request.setRefundId(refundId);
        request.setRefundStatus(outcome);
        if (outcome == RefundStatus.SUCCEEDED) {
            items.forEach(i -> i.setRefundedQuantity(i.getApprovedQuantity()));
        }
        settle(request, items);
        returns.saveAndFlush(request);
        returnItems.saveAllAndFlush(items);
        OrderStatus before = order.getStatus();
        syncOrderStatus(order);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("returnId", returnId.toString());
        details.put("refundId", refundId.toString());
        details.put("refundStatus", outcome.name());
        history.save(OrderHistoryEntity.of(order, ACTION_REFUND_RESULT, before, null, details));
        return ReturnView.of(request, order, items, soldLines(tenantId, order.getOrderId()));
    }

    @Override
    @Transactional
    public ReturnView applyStockReceived(UUID tenantId, UUID returnId, List<ReceivedLine> lines, UUID stockOperationId) {
        ReturnRequestEntity request = find(tenantId, returnId);
        OrderEntity order = lockOrder(tenantId, request.getOrderId());
        request = lockReturn(tenantId, returnId);
        if (request.getStatus() == ReturnStatus.REQUESTED || request.getStatus() == ReturnStatus.REJECTED) {
            throw DomainException.conflict("RETURN_NOT_APPROVED", "Yêu cầu trả hàng chưa được duyệt.");
        }
        List<ReturnItemEntity> items = returnItems.findByTenantIdAndReturnIdOrderByCreatedAtAsc(tenantId, returnId);
        Map<UUID, ReturnItemEntity> byId = items.stream().collect(Collectors.toMap(ReturnItemEntity::getReturnItemId, Function.identity()));
        Map<UUID, OrderItemEntity> sold = soldLines(tenantId, order.getOrderId());
        Map<String, Object> received = new LinkedHashMap<>();
        for (ReceivedLine line : lines == null ? List.<ReceivedLine>of() : lines) {
            ReturnItemEntity item = byId.get(line.returnItemId());
            if (item == null) {
                throw DomainException.badRequest("RETURN_ITEM_NOT_FOUND", "Dòng trả hàng không thuộc yêu cầu này.");
            }
            if (line.receivedQuantity() == null || line.receivedQuantity().signum() < 0) {
                throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng đã nhận không hợp lệ.");
            }
            BigDecimal quantity = MoneyMath.quantity(line.receivedQuantity(), sold.get(item.getOrderItemId()).getQuantityScaleSnapshot());
            if (quantity.compareTo(item.getApprovedQuantity()) > 0) {
                throw DomainException.conflict("RECEIVED_EXCEEDS_APPROVED", "Số lượng nhận về vượt số lượng được duyệt trả.");
            }
            item.setReceivedQuantity(quantity);
            received.put(item.getReturnItemId().toString(), quantity);
        }
        boolean all = true;
        boolean any = false;
        for (ReturnItemEntity item : items) {
            if (item.getReceivedQuantity().signum() > 0) {
                any = true;
            }
            if (item.getReceivedQuantity().compareTo(item.getApprovedQuantity()) < 0) {
                all = false;
            }
        }
        request.setStockReturnStatus(all ? StockReturnStatus.RECEIVED : any ? StockReturnStatus.PARTIAL : StockReturnStatus.PENDING);
        settle(request, items);
        returns.saveAndFlush(request);
        returnItems.saveAllAndFlush(items);
        OrderStatus before = order.getStatus();
        syncOrderStatus(order);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("returnId", returnId.toString());
        details.put("stockReturnStatus", request.getStockReturnStatus().name());
        details.put("received", received);
        if (stockOperationId != null) {
            details.put("stockOperationId", stockOperationId.toString());
        }
        history.save(OrderHistoryEntity.of(order, ACTION_STOCK_RECEIVED, before, null, details));
        return ReturnView.of(request, order, items, sold);
    }

    // --- rules ---------------------------------------------------------------------------------------------------

    /** Refund share of a line: its total after discount, pro rata to the quantity returned. */
    static BigDecimal refundFor(OrderItemEntity line, BigDecimal quantity) {
        if (quantity.signum() == 0 || line.getQuantity().signum() == 0) {
            return BigDecimal.ZERO.setScale(MoneyMath.MONEY_SCALE);
        }
        if (quantity.compareTo(line.getQuantity()) == 0) {
            return MoneyMath.money(line.getLineTotalAmount());
        }
        return MoneyMath.money(line.getLineTotalAmount().multiply(quantity).divide(line.getQuantity(), 6, RoundingMode.HALF_UP));
    }

    private static BigDecimal normalizeQuantity(BigDecimal raw, OrderItemEntity line) {
        if (raw == null || raw.signum() <= 0) {
            throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng trả phải lớn hơn 0.");
        }
        BigDecimal quantity = MoneyMath.quantity(raw, line.getQuantityScaleSnapshot());
        if (quantity.signum() <= 0) {
            throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng trả phải lớn hơn 0.");
        }
        return quantity;
    }

    private static Map<UUID, BigDecimal> approvedQuantities(List<ReturnItemEntity> items, List<ReturnLine> approvedLines,
                                                            Map<UUID, OrderItemEntity> sold) {
        Map<UUID, BigDecimal> result = new HashMap<>();
        if (approvedLines == null || approvedLines.isEmpty()) {
            items.forEach(i -> result.put(i.getOrderItemId(), i.getRequestedQuantity()));
            return result;
        }
        Map<UUID, ReturnItemEntity> byOrderItem = items.stream().collect(Collectors.toMap(ReturnItemEntity::getOrderItemId, Function.identity()));
        for (ReturnLine line : approvedLines) {
            ReturnItemEntity item = byOrderItem.get(line.orderItemId());
            if (item == null) {
                throw DomainException.badRequest("RETURN_ITEM_NOT_FOUND", "Dòng hàng không thuộc yêu cầu trả này.");
            }
            if (line.quantity() == null || line.quantity().signum() < 0) {
                throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng duyệt không hợp lệ.");
            }
            BigDecimal quantity = MoneyMath.quantity(line.quantity(), sold.get(item.getOrderItemId()).getQuantityScaleSnapshot());
            if (quantity.compareTo(item.getRequestedQuantity()) > 0) {
                throw DomainException.badRequest("APPROVED_EXCEEDS_REQUESTED", "Số lượng duyệt không được vượt số lượng yêu cầu.");
            }
            result.put(item.getOrderItemId(), quantity);
        }
        return result; // lines left out are approved at 0
    }

    /**
     * Per sold line, how much other returns already tie up: requested quantity while a request is pending, approved
     * quantity once decided; rejected requests free their lines.
     */
    private Map<UUID, BigDecimal> claimedQuantities(UUID tenantId, UUID orderId, UUID excludeReturnId) {
        Map<UUID, ReturnStatus> statuses = returns.findByTenantIdAndOrderIdOrderByCreatedAtAsc(tenantId, orderId).stream()
                .collect(Collectors.toMap(ReturnRequestEntity::getReturnId, ReturnRequestEntity::getStatus));
        Map<UUID, BigDecimal> claimed = new HashMap<>();
        for (ReturnItemEntity item : returnItems.findByTenantIdAndOrderId(tenantId, orderId)) {
            if (item.getReturnId().equals(excludeReturnId)) {
                continue;
            }
            ReturnStatus status = statuses.get(item.getReturnId());
            BigDecimal quantity = switch (status) {
                case REQUESTED -> item.getRequestedQuantity();
                case REJECTED -> BigDecimal.ZERO;
                case APPROVED, PROCESSING, COMPLETED -> item.getApprovedQuantity();
            };
            claimed.merge(item.getOrderItemId(), quantity, BigDecimal::add);
        }
        return claimed;
    }

    private static boolean moneySettled(ReturnRequestEntity request) {
        return request.getRefundStatus() == RefundStatus.SUCCEEDED
                || (request.getRefundStatus() == RefundStatus.NONE && request.getRefundAmount().signum() == 0);
    }

    /** APPROVED → PROCESSING once the money is back → COMPLETED once the goods are too. Either side may finish first. */
    private static void settle(ReturnRequestEntity request, List<ReturnItemEntity> items) {
        if (request.getStatus() == ReturnStatus.REQUESTED || request.getStatus() == ReturnStatus.REJECTED) {
            return;
        }
        boolean goodsBack = request.getStockReturnStatus() == StockReturnStatus.RECEIVED
                || request.getStockReturnStatus() == StockReturnStatus.NOT_REQUIRED;
        if (moneySettled(request) && goodsBack) {
            request.setStatus(ReturnStatus.COMPLETED);
        } else if (moneySettled(request)) {
            request.setStatus(ReturnStatus.PROCESSING);
        } else {
            request.setStatus(ReturnStatus.APPROVED);
        }
    }

    /** Order status from its returns: processing while one is open; otherwise by how much of each line came back. */
    private void syncOrderStatus(OrderEntity order) {
        if (!RETURNABLE.contains(order.getStatus()) && order.getStatus() != OrderStatus.RETURNED) {
            return;
        }
        UUID tenantId = order.getTenantId();
        List<ReturnRequestEntity> all = returns.findByTenantIdAndOrderIdOrderByCreatedAtAsc(tenantId, order.getOrderId());
        OrderStatus next;
        if (all.stream().anyMatch(r -> OPEN.contains(r.getStatus()))) {
            next = OrderStatus.RETURN_PROCESSING;
        } else {
            Set<UUID> completed = all.stream().filter(r -> r.getStatus() == ReturnStatus.COMPLETED)
                    .map(ReturnRequestEntity::getReturnId).collect(Collectors.toSet());
            Map<UUID, BigDecimal> returned = new HashMap<>();
            for (ReturnItemEntity item : returnItems.findByTenantIdAndOrderId(tenantId, order.getOrderId())) {
                if (completed.contains(item.getReturnId())) {
                    returned.merge(item.getOrderItemId(), item.getApprovedQuantity(), BigDecimal::add);
                }
            }
            List<OrderItemEntity> sold = orderItems.findByTenantIdAndOrderIdOrderByCreatedAtAsc(tenantId, order.getOrderId());
            boolean any = returned.values().stream().anyMatch(q -> q.signum() > 0);
            boolean all_ = sold.stream().allMatch(l -> returned.getOrDefault(l.getOrderItemId(), BigDecimal.ZERO).compareTo(l.getQuantity()) >= 0);
            next = all_ ? OrderStatus.RETURNED : any ? OrderStatus.PARTIALLY_RETURNED : OrderStatus.COMPLETED;
        }
        if (next != order.getStatus()) {
            order.setStatus(next);
            orders.saveAndFlush(order);
        }
    }

    private static RefundStatus parseRefundStatus(String status) {
        try {
            return RefundStatus.valueOf(status == null ? "" : status.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw DomainException.badRequest("INVALID_REFUND_STATUS", "Trạng thái hoàn tiền không hợp lệ: " + status);
        }
    }

    // --- lookups -------------------------------------------------------------------------------------------------

    private OrderEntity lockOrder(UUID tenantId, UUID orderId) {
        return orders.lockByTenantIdAndOrderId(tenantId, orderId)
                .orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
    }

    private ReturnRequestEntity find(UUID tenantId, UUID returnId) {
        return returns.findByTenantIdAndReturnId(tenantId, returnId)
                .orElseThrow(() -> DomainException.notFound("RETURN_NOT_FOUND", "Không tìm thấy yêu cầu trả hàng."));
    }

    private ReturnRequestEntity lockReturn(UUID tenantId, UUID returnId) {
        return returns.lockByTenantIdAndReturnId(tenantId, returnId)
                .orElseThrow(() -> DomainException.notFound("RETURN_NOT_FOUND", "Không tìm thấy yêu cầu trả hàng."));
    }

    private Map<UUID, OrderItemEntity> soldLines(UUID tenantId, UUID orderId) {
        return orderItems.findByTenantIdAndOrderIdOrderByCreatedAtAsc(tenantId, orderId).stream()
                .collect(Collectors.toMap(OrderItemEntity::getOrderItemId, Function.identity(), (a, b) -> a, LinkedHashMap::new));
    }

    private ReturnView view(ReturnRequestEntity request, OrderEntity order) {
        return ReturnView.of(request, order, returnItems.findByTenantIdAndReturnIdOrderByCreatedAtAsc(request.getTenantId(), request.getReturnId()),
                soldLines(request.getTenantId(), request.getOrderId()));
    }
}
