package com.ragpos.order_service.adapter.out.persistence;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.application.command.ManageReturns;
import com.ragpos.order_service.application.command.ManageReturns.Line;
import com.ragpos.order_service.application.command.ManageReturns.Received;
import com.ragpos.order_service.application.query.ReturnView;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * sales_db return_requests / return_items with JdbcClient. Lock order: orders row, then order_items, then the
 * return_requests row, so create/approve/settle on the same order serialize.
 */
@Repository
class ReturnPersistence implements ManageReturns.Store {

    private static final Set<String> RETURNABLE_ORDER = Set.of("COMPLETED", "RETURN_PROCESSING", "PARTIALLY_RETURNED");
    private static final Set<String> RETURN_STATUSES = Set.of("REQUESTED", "APPROVED", "REJECTED", "PROCESSING", "COMPLETED");
    private static final UUID NO_RETURN = new UUID(0, 0);
    private static final BigDecimal ZERO_MONEY = BigDecimal.ZERO.setScale(2);

    private final JdbcClient jdbc;
    private final ObjectProvider<IdempotencyService> idempotency;
    private final ObjectMapper objectMapper;

    ReturnPersistence(JdbcClient jdbc, ObjectProvider<IdempotencyService> idempotency, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.idempotency = idempotency;
        this.objectMapper = objectMapper;
    }

    // --- commands ------------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public ReturnView create(ManageReturns.Create command) {
        IdempotencyService operations = idempotency.getObject();
        UUID tenant = command.tenantId();
        IdempotentRequest request = new IdempotentRequest(tenant, ManageReturns.OPERATION_CREATE,
                command.idempotencyKey(),
                operations.hash(command.actorId(), new CreatePayload(command.orderId(), command.reason(), command.lines(),
                        command.refundMethod())),
                command.actorId(), "order-service");
        Created created = operations.execute(request, Created.class, operationId -> {
            OrderRow order = lockOrder(tenant, command.orderId());
            if (!RETURNABLE_ORDER.contains(order.status())) {
                throw DomainException.conflict("ORDER_NOT_RETURNABLE", "Chỉ trả hàng cho đơn đã hoàn tất và chưa trả hết.");
            }
            Map<UUID, SoldLine> sold = soldLines(tenant, order.orderId());
            Map<UUID, Claim> claims = claims(tenant, order.orderId(), NO_RETURN);
            UUID returnId = UUID.randomUUID();
            BigDecimal expected = BigDecimal.ZERO;
            List<Object[]> items = new ArrayList<>();
            for (Line line : command.lines()) {
                SoldLine soldLine = sold.get(line.orderItemId());
                if (soldLine == null) {
                    throw DomainException.badRequest("RETURN_ITEM_NOT_IN_ORDER", "Dòng hàng không thuộc đơn này.");
                }
                BigDecimal quantity = quantity(line.quantity(), soldLine);
                Claim claim = claims.getOrDefault(soldLine.orderItemId(), Claim.NONE);
                BigDecimal remaining = soldLine.quantity().subtract(claim.claimed());
                if (quantity.compareTo(remaining) > 0) {
                    throw exceedsSold(soldLine, remaining);
                }
                expected = expected.add(ManageReturns.refundFor(soldLine.lineTotal(), soldLine.quantity(), quantity,
                        claim.approvedQuantity(), claim.approvedAmount()));
                items.add(new Object[] {soldLine.orderItemId(), quantity});
            }
            jdbc.sql("""
                    INSERT INTO return_requests (return_id, tenant_id, order_id, status, reason, refund_amount,
                        refund_status, stock_return_status, requested_by, refund_method)
                    VALUES (:id, :tenant, :order, 'REQUESTED', :reason, :amount, 'NONE', 'PENDING', :actor, :method)
                    """).param("id", returnId).param("tenant", tenant).param("order", order.orderId())
                    .param("reason", command.reason()).param("amount", expected).param("actor", command.actorId())
                    .param("method", command.refundMethod()).update();
            for (Object[] item : items) {
                jdbc.sql("""
                        INSERT INTO return_items (return_item_id, tenant_id, return_id, order_id, order_item_id,
                            requested_quantity, created_at, updated_at)
                        VALUES (:id, :tenant, :return, :order, :item, :quantity, clock_timestamp(), clock_timestamp())
                        """).param("id", UUID.randomUUID()).param("tenant", tenant).param("return", returnId)
                        .param("order", order.orderId()).param("item", item[0]).param("quantity", item[1]).update();
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("return_id", returnId.toString());
            details.put("reason", command.reason());
            details.put("refund_amount", expected);
            details.put("lines", items.size());
            history(tenant, order.orderId(), "RETURN_REQUESTED", order.status(), order.status(), command.actorId(),
                    null, details);
            return new Created(returnId);
        });
        return find(tenant, created.returnId()).orElseThrow();
    }

    @Override
    @Transactional
    public ReturnView approve(UUID tenant, UUID actor, UUID returnId, List<Line> override, String note) {
        Locked locked = lock(tenant, returnId);
        if (!"REQUESTED".equals(locked.request().status())) {
            throw DomainException.conflict("RETURN_ALREADY_DECIDED", "Yêu cầu trả hàng đã được xử lý.");
        }
        UUID orderId = locked.order().orderId();
        Map<UUID, SoldLine> sold = soldLines(tenant, orderId);
        List<ItemRow> items = items(tenant, returnId);
        Map<UUID, BigDecimal> approved = approvedQuantities(items, override, sold);
        Map<UUID, Claim> others = claims(tenant, orderId, returnId);
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal totalQuantity = BigDecimal.ZERO;
        for (ItemRow item : items) {
            SoldLine soldLine = sold.get(item.orderItemId());
            BigDecimal quantity = approved.getOrDefault(item.orderItemId(), BigDecimal.ZERO);
            Claim claim = others.getOrDefault(item.orderItemId(), Claim.NONE);
            BigDecimal remaining = soldLine.quantity().subtract(claim.claimed());
            if (quantity.compareTo(remaining) > 0) {
                throw exceedsSold(soldLine, remaining);
            }
            BigDecimal amount = ManageReturns.refundFor(soldLine.lineTotal(), soldLine.quantity(), quantity,
                    claim.approvedQuantity(), claim.approvedAmount());
            total = total.add(amount);
            totalQuantity = totalQuantity.add(quantity);
            jdbc.sql("""
                    UPDATE return_items SET approved_quantity = :quantity, approved_refund_amount = :amount,
                        updated_at = CURRENT_TIMESTAMP
                    WHERE tenant_id = :tenant AND return_item_id = :id
                    """).param("quantity", quantity).param("amount", amount).param("tenant", tenant)
                    .param("id", item.returnItemId()).update();
        }
        if (totalQuantity.signum() == 0) {
            throw DomainException.badRequest("RETURN_NOTHING_APPROVED", "Không duyệt dòng nào; hãy dùng Từ chối thay vì Duyệt.");
        }
        String refundStatus = total.signum() > 0 ? "PENDING" : "NONE";
        String status = ManageReturns.settle(refundStatus, total, "PENDING");
        if (!"APPROVED".equals(status)) {
            markRefunded(tenant, returnId); // nothing to refund: money side is settled
        }
        jdbc.sql("""
                UPDATE return_requests SET status = :status, refund_amount = :amount, refund_status = :refund,
                    stock_return_status = 'PENDING', approved_by = :actor, decided_at = CURRENT_TIMESTAMP,
                    decision_reason = :note, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND return_id = :id
                """).param("status", status).param("amount", total).param("refund", refundStatus)
                .param("actor", actor).param("note", note, Types.VARCHAR).param("tenant", tenant).param("id", returnId)
                .update();
        String after = syncOrderStatus(tenant, locked.order());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("return_id", returnId.toString());
        details.put("refund_amount", total);
        details.put("refund_status", refundStatus);
        if (note != null) {
            details.put("note", note);
        }
        history(tenant, orderId, "RETURN_APPROVED", locked.order().status(), after, actor, null, details);
        return find(tenant, returnId).orElseThrow();
    }

    @Override
    @Transactional
    public ReturnView reject(UUID tenant, UUID actor, UUID returnId, String reason) {
        Locked locked = lock(tenant, returnId);
        if (!"REQUESTED".equals(locked.request().status())) {
            throw DomainException.conflict("RETURN_ALREADY_DECIDED", "Yêu cầu trả hàng đã được xử lý.");
        }
        jdbc.sql("""
                UPDATE return_requests SET status = 'REJECTED', approved_by = :actor, decided_at = CURRENT_TIMESTAMP,
                    decision_reason = :reason, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND return_id = :id
                """).param("actor", actor).param("reason", reason).param("tenant", tenant).param("id", returnId)
                .update();
        String status = locked.order().status();
        history(tenant, locked.order().orderId(), "RETURN_REJECTED", status, status, actor, null,
                Map.of("return_id", returnId.toString(), "reason", reason));
        return find(tenant, returnId).orElseThrow();
    }

    @Override
    @Transactional
    public ReturnView recordRefund(UUID tenant, UUID returnId, UUID refundId, String status, String errorCode,
                                   String sourceService) {
        Locked locked = lock(tenant, returnId);
        RequestRow request = locked.request();
        if ("REQUESTED".equals(request.status()) || "REJECTED".equals(request.status())) {
            throw DomainException.conflict("RETURN_NOT_APPROVED", "Yêu cầu trả hàng chưa được duyệt.");
        }
        if ("NONE".equals(request.refundStatus())) {
            throw DomainException.conflict("REFUND_NOT_EXPECTED", "Yêu cầu trả hàng này không cần hoàn tiền.");
        }
        if (request.refundId() != null && refundId != null && !request.refundId().equals(refundId)) {
            throw DomainException.conflict("REFUND_MISMATCH", "Mã hoàn tiền không khớp với yêu cầu trả hàng.");
        }
        UUID nextRefundId = refundId == null ? request.refundId() : refundId;
        if ("SUCCEEDED".equals(request.refundStatus())
                || (status.equals(request.refundStatus()) && Objects.equals(nextRefundId, request.refundId()))) {
            return find(tenant, returnId).orElseThrow(); // replay: nothing changes
        }
        if ("SUCCEEDED".equals(status)) {
            markRefunded(tenant, returnId);
        }
        String next = ManageReturns.settle(status, request.refundAmount(), request.stockStatus());
        jdbc.sql("""
                UPDATE return_requests SET refund_id = CAST(:refund AS uuid), refund_status = :refundStatus,
                    status = :status, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND return_id = :id
                """).param("refund", nextRefundId == null ? null : nextRefundId.toString(), Types.VARCHAR)
                .param("refundStatus", status).param("status", next).param("tenant", tenant).param("id", returnId)
                .update();
        String after = syncOrderStatus(tenant, locked.order());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("return_id", returnId.toString());
        details.put("refund_id", nextRefundId == null ? null : nextRefundId.toString());
        details.put("refund_status", status);
        if (errorCode != null) {
            details.put("error_code", errorCode);
        }
        history(tenant, locked.order().orderId(), "RETURN_REFUND_RESULT", locked.order().status(), after, null,
                sourceService, details);
        return find(tenant, returnId).orElseThrow();
    }

    @Override
    @Transactional
    public ReturnView stockReceived(UUID tenant, UUID returnId, List<Received> lines, UUID stockOperationId,
                                    String sourceService) {
        Locked locked = lock(tenant, returnId);
        RequestRow request = locked.request();
        if ("REQUESTED".equals(request.status()) || "REJECTED".equals(request.status())) {
            throw DomainException.conflict("RETURN_NOT_APPROVED", "Yêu cầu trả hàng chưa được duyệt.");
        }
        Map<UUID, SoldLine> sold = soldLines(tenant, locked.order().orderId());
        Map<UUID, ItemRow> byId = new LinkedHashMap<>();
        items(tenant, returnId).forEach(item -> byId.put(item.returnItemId(), item));
        Map<UUID, BigDecimal> received = new HashMap<>();
        byId.values().forEach(item -> received.put(item.returnItemId(), item.receivedQuantity()));
        Map<String, Object> changed = new LinkedHashMap<>();
        for (Received line : lines) {
            ItemRow item = byId.get(line.returnItemId());
            if (item == null) {
                throw DomainException.badRequest("RETURN_ITEM_NOT_FOUND", "Dòng trả hàng không thuộc yêu cầu này.");
            }
            BigDecimal quantity = quantity(line.receivedQuantity(), sold.get(item.orderItemId()));
            if (quantity.compareTo(item.approvedQuantity()) > 0) {
                throw new DomainException(HttpStatus.CONFLICT, "RECEIVED_EXCEEDS_APPROVED",
                        "Số lượng nhận về vượt số lượng được duyệt trả.",
                        Map.of(item.returnItemId().toString(), "approved " + item.approvedQuantity().toPlainString()));
            }
            if (quantity.compareTo(item.receivedQuantity()) > 0) { // cumulative: only ever grows
                received.put(item.returnItemId(), quantity);
                changed.put(item.returnItemId().toString(), quantity);
                jdbc.sql("""
                        UPDATE return_items SET received_quantity = :quantity, updated_at = CURRENT_TIMESTAMP
                        WHERE tenant_id = :tenant AND return_item_id = :id
                        """).param("quantity", quantity).param("tenant", tenant).param("id", item.returnItemId())
                        .update();
            }
        }
        if (changed.isEmpty()) {
            return find(tenant, returnId).orElseThrow(); // replay of an already recorded receipt
        }
        boolean all = byId.values().stream()
                .allMatch(item -> received.get(item.returnItemId()).compareTo(item.approvedQuantity()) >= 0);
        boolean any = received.values().stream().anyMatch(quantity -> quantity.signum() > 0);
        String stockStatus = all ? "RECEIVED" : any ? "PARTIAL" : "PENDING";
        String next = ManageReturns.settle(request.refundStatus(), request.refundAmount(), stockStatus);
        jdbc.sql("""
                UPDATE return_requests SET stock_return_status = :stock, status = :status, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND return_id = :id
                """).param("stock", stockStatus).param("status", next).param("tenant", tenant).param("id", returnId)
                .update();
        String after = syncOrderStatus(tenant, locked.order());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("return_id", returnId.toString());
        details.put("stock_return_status", stockStatus);
        details.put("received", changed);
        if (stockOperationId != null) {
            details.put("stock_operation_id", stockOperationId.toString());
        }
        history(tenant, locked.order().orderId(), "RETURN_STOCK_RECEIVED", locked.order().status(), after, null,
                sourceService, details);
        return find(tenant, returnId).orElseThrow();
    }

    // --- queries -------------------------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Optional<ReturnView> find(UUID tenant, UUID returnId) {
        return jdbc.sql(VIEW_SQL + " WHERE r.tenant_id = :tenant AND r.return_id = :id")
                .param("tenant", tenant).param("id", returnId)
                .query((rs, index) -> header(rs)).optional()
                .map(view -> withItems(tenant, view));
    }

    @Override
    @Transactional(readOnly = true)
    public ReturnView.Page list(UUID tenant, UUID orderId, String status, int page, int size) {
        if (status != null && !RETURN_STATUSES.contains(status)) {
            throw DomainException.badRequest("INVALID_RETURN_STATUS", "Trạng thái trả hàng không hợp lệ.");
        }
        String where = """
                 WHERE r.tenant_id = :tenant AND (CAST(:order AS uuid) IS NULL OR r.order_id = CAST(:order AS uuid))
                   AND (CAST(:status AS varchar) IS NULL OR r.status = CAST(:status AS varchar))""";
        String order = orderId == null ? null : orderId.toString();
        long total = jdbc.sql("SELECT count(*) FROM return_requests r\n" + where)
                .param("tenant", tenant).param("order", order, Types.VARCHAR).param("status", status, Types.VARCHAR)
                .query(Long.class).single();
        List<ReturnView> items = jdbc.sql(VIEW_SQL + where
                        + " ORDER BY r.created_at DESC, r.return_id LIMIT :limit OFFSET :offset")
                .param("tenant", tenant).param("order", order, Types.VARCHAR).param("status", status, Types.VARCHAR)
                .param("limit", size).param("offset", (long) page * size)
                .query((rs, index) -> header(rs)).list().stream().map(view -> withItems(tenant, view)).toList();
        return new ReturnView.Page(items, page, size, total, (int) ((total + size - 1) / size));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ManageReturns.RefundCall> pendingRefund(UUID tenant, UUID returnId) {
        return jdbc.sql("""
                SELECT r.return_id, r.order_id, r.approved_by, r.refund_amount, r.reason, r.refund_method,
                    o.payment_id, o.currency
                FROM return_requests r JOIN orders o ON o.tenant_id = r.tenant_id AND o.order_id = r.order_id
                WHERE r.tenant_id = :tenant AND r.return_id = :id AND r.status = 'APPROVED'
                  AND r.refund_status IN ('PENDING', 'FAILED') AND r.refund_amount > 0
                """).param("tenant", tenant).param("id", returnId)
                .query((rs, index) -> new ManageReturns.RefundCall(tenant, rs.getObject("approved_by", UUID.class),
                        rs.getObject("payment_id", UUID.class), rs.getObject("order_id", UUID.class), returnId,
                        rs.getBigDecimal("refund_amount"), rs.getString("currency").trim(), rs.getString("reason"),
                        null, rs.getString("refund_method")))
                .optional()
                .map(call -> new ManageReturns.RefundCall(call.tenantId(), call.actorId(), call.paymentId(),
                        call.orderId(), call.returnId(), call.amount(), call.currency(), call.reason(),
                        jdbc.sql("""
                                SELECT ri.order_item_id, ri.return_item_id, oi.product_id, ri.approved_quantity,
                                    ri.approved_refund_amount
                                FROM return_items ri JOIN order_items oi
                                  ON oi.tenant_id = ri.tenant_id AND oi.order_item_id = ri.order_item_id
                                WHERE ri.tenant_id = :tenant AND ri.return_id = :id
                                  AND ri.approved_quantity > 0 AND ri.approved_refund_amount > 0
                                ORDER BY ri.created_at, ri.return_item_id
                                """).param("tenant", tenant).param("id", returnId)
                                .query((rs, index) -> new ManageReturns.RefundItem(
                                        rs.getObject("order_item_id", UUID.class),
                                        rs.getObject("return_item_id", UUID.class),
                                        rs.getObject("product_id", UUID.class), rs.getBigDecimal("approved_quantity"),
                                        rs.getBigDecimal("approved_refund_amount")))
                                .list(), call.refundMethod()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ManageReturns.PendingRefund> pendingRefunds(int limit, int minAgeSeconds) {
        return jdbc.sql("""
                SELECT tenant_id, return_id FROM return_requests
                WHERE status = 'APPROVED' AND refund_status = 'PENDING' AND refund_id IS NULL AND refund_amount > 0
                  AND updated_at < CURRENT_TIMESTAMP - make_interval(secs => :age)
                ORDER BY updated_at, return_id LIMIT :limit
                """).param("age", minAgeSeconds).param("limit", limit)
                .query((rs, index) -> new ManageReturns.PendingRefund(rs.getObject("tenant_id", UUID.class),
                        rs.getObject("return_id", UUID.class)))
                .list();
    }

    // --- rules ---------------------------------------------------------------------------------------------------

    /** Order status from its returns: processing while one is open, else by how much of each line came back. */
    private String syncOrderStatus(UUID tenant, OrderRow order) {
        if (!RETURNABLE_ORDER.contains(order.status()) && !"RETURNED".equals(order.status())) {
            return order.status();
        }
        boolean open = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM return_requests WHERE tenant_id = :tenant AND order_id = :order
                    AND status IN ('APPROVED', 'PROCESSING'))
                """).param("tenant", tenant).param("order", order.orderId()).query(Boolean.class).single();
        String next;
        if (open) {
            next = "RETURN_PROCESSING";
        } else {
            List<BigDecimal[]> lines = jdbc.sql("""
                    SELECT oi.quantity, COALESCE((SELECT SUM(ri.approved_quantity) FROM return_items ri
                        JOIN return_requests r ON r.tenant_id = ri.tenant_id AND r.return_id = ri.return_id
                        WHERE ri.tenant_id = oi.tenant_id AND ri.order_item_id = oi.order_item_id
                          AND r.status = 'COMPLETED'), 0) AS returned
                    FROM order_items oi WHERE oi.tenant_id = :tenant AND oi.order_id = :order
                    """).param("tenant", tenant).param("order", order.orderId())
                    .query((rs, index) -> new BigDecimal[] {rs.getBigDecimal("quantity"), rs.getBigDecimal("returned")})
                    .list();
            boolean all = lines.stream().allMatch(line -> line[1].compareTo(line[0]) >= 0);
            boolean any = lines.stream().anyMatch(line -> line[1].signum() > 0);
            next = all ? "RETURNED" : any ? "PARTIALLY_RETURNED" : "COMPLETED";
        }
        if (!next.equals(order.status())) {
            jdbc.sql("""
                    UPDATE orders SET status = :status, updated_at = CURRENT_TIMESTAMP
                    WHERE tenant_id = :tenant AND order_id = :order
                    """).param("status", next).param("tenant", tenant).param("order", order.orderId()).update();
        }
        return next;
    }

    private Map<UUID, BigDecimal> approvedQuantities(List<ItemRow> items, List<Line> override, Map<UUID, SoldLine> sold) {
        Map<UUID, BigDecimal> result = new HashMap<>();
        if (override.isEmpty()) {
            items.forEach(item -> result.put(item.orderItemId(), item.requestedQuantity()));
            return result;
        }
        Map<UUID, ItemRow> byOrderItem = new HashMap<>();
        items.forEach(item -> byOrderItem.put(item.orderItemId(), item));
        for (Line line : override) {
            ItemRow item = byOrderItem.get(line.orderItemId());
            if (item == null) {
                throw DomainException.badRequest("RETURN_ITEM_NOT_FOUND", "Dòng hàng không thuộc yêu cầu trả này.");
            }
            BigDecimal quantity = quantity(line.quantity(), sold.get(item.orderItemId()));
            if (quantity.compareTo(item.requestedQuantity()) > 0) {
                throw DomainException.badRequest("APPROVED_EXCEEDS_REQUESTED", "Số lượng duyệt không được vượt số lượng yêu cầu.");
            }
            result.put(item.orderItemId(), quantity);
        }
        return result;
    }

    /** Rejects quantities finer than the product's unit allows instead of rounding them. */
    private static BigDecimal quantity(BigDecimal raw, SoldLine line) {
        if (raw.stripTrailingZeros().scale() > line.quantityScale()) {
            throw DomainException.badRequest("INVALID_QUANTITY",
                    "Số lượng vượt số chữ số thập phân cho phép của sản phẩm (" + line.quantityScale() + ").");
        }
        return raw.setScale(3);
    }

    private static DomainException exceedsSold(SoldLine line, BigDecimal remaining) {
        return new DomainException(HttpStatus.CONFLICT, "RETURN_EXCEEDS_SOLD", "Số lượng trả vượt số đã bán còn lại.",
                Map.of(line.orderItemId().toString(),
                        line.productName() + ": còn có thể trả " + remaining.stripTrailingZeros().toPlainString()));
    }

    // --- rows ----------------------------------------------------------------------------------------------------

    private Locked lock(UUID tenant, UUID returnId) {
        UUID orderId = jdbc.sql("SELECT order_id FROM return_requests WHERE tenant_id = :tenant AND return_id = :id")
                .param("tenant", tenant).param("id", returnId).query(UUID.class).optional()
                .orElseThrow(() -> DomainException.notFound("RETURN_NOT_FOUND", "Không tìm thấy yêu cầu trả hàng."));
        OrderRow order = lockOrder(tenant, orderId);
        RequestRow request = jdbc.sql("""
                SELECT status, refund_amount, refund_id, refund_status, stock_return_status FROM return_requests
                WHERE tenant_id = :tenant AND return_id = :id FOR UPDATE
                """).param("tenant", tenant).param("id", returnId)
                .query((rs, index) -> new RequestRow(rs.getString("status"), rs.getBigDecimal("refund_amount"),
                        rs.getObject("refund_id", UUID.class), rs.getString("refund_status"),
                        rs.getString("stock_return_status")))
                .single();
        return new Locked(order, request);
    }

    private OrderRow lockOrder(UUID tenant, UUID orderId) {
        return jdbc.sql("SELECT order_id, status FROM orders WHERE tenant_id = :tenant AND order_id = :order FOR UPDATE")
                .param("tenant", tenant).param("order", orderId)
                .query((rs, index) -> new OrderRow(rs.getObject("order_id", UUID.class), rs.getString("status")))
                .optional()
                .orElseThrow(() -> DomainException.notFound("ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
    }

    /** Sold lines, locked so concurrent returns of the same order check cumulative quantities one at a time. */
    private Map<UUID, SoldLine> soldLines(UUID tenant, UUID orderId) {
        Map<UUID, SoldLine> lines = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT order_item_id, product_name_snapshot, quantity_scale_snapshot, quantity, line_total_amount
                FROM order_items WHERE tenant_id = :tenant AND order_id = :order
                ORDER BY created_at, order_item_id FOR UPDATE
                """).param("tenant", tenant).param("order", orderId)
                .query((rs, index) -> new SoldLine(rs.getObject("order_item_id", UUID.class),
                        rs.getString("product_name_snapshot"), rs.getInt("quantity_scale_snapshot"),
                        rs.getBigDecimal("quantity"), rs.getBigDecimal("line_total_amount")))
                .list().forEach(line -> lines.put(line.orderItemId(), line));
        return lines;
    }

    /**
     * Per sold line, what other returns tie up: requested quantity while pending, approved once decided, nothing
     * when rejected; plus the approved quantity/amount used for the last-return remainder.
     */
    private Map<UUID, Claim> claims(UUID tenant, UUID orderId, UUID excludeReturnId) {
        Map<UUID, Claim> claims = new HashMap<>();
        jdbc.sql("""
                SELECT ri.order_item_id,
                    SUM(CASE r.status WHEN 'REQUESTED' THEN ri.requested_quantity WHEN 'REJECTED' THEN 0
                        ELSE ri.approved_quantity END) AS claimed,
                    SUM(CASE WHEN r.status IN ('APPROVED', 'PROCESSING', 'COMPLETED') THEN ri.approved_quantity
                        ELSE 0 END) AS approved_quantity,
                    SUM(CASE WHEN r.status IN ('APPROVED', 'PROCESSING', 'COMPLETED') THEN ri.approved_refund_amount
                        ELSE 0 END) AS approved_amount
                FROM return_items ri JOIN return_requests r ON r.tenant_id = ri.tenant_id AND r.return_id = ri.return_id
                WHERE ri.tenant_id = :tenant AND ri.order_id = :order AND ri.return_id <> :exclude
                GROUP BY ri.order_item_id
                """).param("tenant", tenant).param("order", orderId).param("exclude", excludeReturnId)
                .query((rs, index) -> Map.entry(rs.getObject("order_item_id", UUID.class),
                        new Claim(rs.getBigDecimal("claimed"), rs.getBigDecimal("approved_quantity"),
                                rs.getBigDecimal("approved_amount"))))
                .list().forEach(entry -> claims.put(entry.getKey(), entry.getValue()));
        return claims;
    }

    private List<ItemRow> items(UUID tenant, UUID returnId) {
        return jdbc.sql("""
                SELECT return_item_id, order_item_id, requested_quantity, approved_quantity, received_quantity
                FROM return_items WHERE tenant_id = :tenant AND return_id = :id ORDER BY created_at, return_item_id
                """).param("tenant", tenant).param("id", returnId)
                .query((rs, index) -> new ItemRow(rs.getObject("return_item_id", UUID.class),
                        rs.getObject("order_item_id", UUID.class), rs.getBigDecimal("requested_quantity"),
                        rs.getBigDecimal("approved_quantity"), rs.getBigDecimal("received_quantity")))
                .list();
    }

    private void markRefunded(UUID tenant, UUID returnId) {
        jdbc.sql("""
                UPDATE return_items SET refunded_quantity = approved_quantity, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND return_id = :id
                """).param("tenant", tenant).param("id", returnId).update();
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void discrepancy(UUID tenant, UUID eventId, ReturnView.Incident incident) {
        var operations = idempotency.getObject();
        var request = new IdempotentRequest(tenant, "RETURN_DISCREPANCY_REPORTED", eventId.toString(),
                operations.hash(incident.reportedBy(), incident), incident.reportedBy(), "inventory-service");
        operations.execute(request, UUID.class, ignored -> {
            String status = jdbc.sql("""
                    SELECT o.status FROM orders o JOIN order_items i USING(tenant_id,order_id)
                    JOIN return_items r USING(tenant_id,order_id,order_item_id)
                    WHERE o.tenant_id=:tenant AND o.order_id=:order AND r.return_id=:id
                      AND i.product_id=:product AND r.approved_quantity>0
                    FOR UPDATE OF o
                    """).param("tenant",tenant).param("order",incident.orderId()).param("id",incident.returnId())
                    .param("product",incident.productId()).query(String.class).optional()
                    .orElseThrow(() -> DomainException.notFound("RETURN_NOT_FOUND","Không tìm thấy dòng trả đã duyệt."));
            history(tenant, incident.orderId(), "RETURN_DISCREPANCY_REPORTED", status, status,
                    incident.reportedBy(), "inventory-service", Map.of("eventId",eventId,"incident",incident));
            return incident.incidentId();
        });
    }

    private void history(UUID tenant, UUID orderId, String action, String before, String after, UUID actor,
                         String sourceService, Map<String, Object> details) {
        jdbc.sql("""
                INSERT INTO order_history (history_id, tenant_id, order_id, action, old_status, new_status,
                    actor_user_id, source_service, details, occurred_at)
                VALUES (:id, :tenant, :order, :action, :before, :after, CAST(:actor AS uuid), :source,
                    CAST(:details AS jsonb), CURRENT_TIMESTAMP)
                """).param("id", UUID.randomUUID()).param("tenant", tenant).param("order", orderId)
                .param("action", action).param("before", before).param("after", after)
                .param("actor", actor == null ? null : actor.toString(), Types.VARCHAR)
                .param("source", sourceService, Types.VARCHAR)
                .param("details", objectMapper.writeValueAsString(details)).update();
    }

    private static final String VIEW_SQL = """
            SELECT r.return_id, r.order_id, o.order_number, r.status, r.reason, r.refund_amount, o.currency,
                o.payment_id, r.refund_id, r.refund_status, r.stock_return_status, o.stock_operation_id,
                r.requested_by, r.approved_by, r.decided_at, r.decision_reason, r.created_at, r.updated_at,
                r.refund_method
            FROM return_requests r JOIN orders o ON o.tenant_id = r.tenant_id AND o.order_id = r.order_id
            """;

    private static ReturnView header(ResultSet rs) throws SQLException {
        return new ReturnView(rs.getObject("return_id", UUID.class), rs.getObject("order_id", UUID.class),
                rs.getString("order_number"), rs.getString("status"), rs.getString("reason"),
                rs.getBigDecimal("refund_amount"), rs.getString("currency").trim(), rs.getObject("payment_id", UUID.class),
                rs.getObject("refund_id", UUID.class), rs.getString("refund_status"),
                rs.getString("stock_return_status"), rs.getObject("stock_operation_id", UUID.class),
                rs.getObject("requested_by", UUID.class), rs.getObject("approved_by", UUID.class),
                instant(rs, "decided_at"), rs.getString("decision_reason"), instant(rs, "created_at"),
                instant(rs, "updated_at"), List.of(), List.of(), null, rs.getString("refund_method"));
    }

    private ReturnView withItems(UUID tenant, ReturnView view) {
        List<ReturnView.Item> items = jdbc.sql("""
                SELECT ri.return_item_id, ri.order_item_id, oi.product_id, oi.sku_snapshot, oi.product_name_snapshot,
                    oi.unit_snapshot, oi.quantity_scale_snapshot, oi.quantity, oi.unit_price, oi.line_total_amount,
                    ri.requested_quantity, ri.approved_quantity, ri.approved_refund_amount, ri.received_quantity,
                    ri.refunded_quantity
                FROM return_items ri JOIN order_items oi ON oi.tenant_id = ri.tenant_id AND oi.order_item_id = ri.order_item_id
                WHERE ri.tenant_id = :tenant AND ri.return_id = :id ORDER BY ri.created_at, ri.return_item_id
                """).param("tenant", tenant).param("id", view.returnId())
                .query((rs, index) -> new ReturnView.Item(rs.getObject("return_item_id", UUID.class),
                        rs.getObject("order_item_id", UUID.class), rs.getObject("product_id", UUID.class),
                        rs.getString("sku_snapshot"), rs.getString("product_name_snapshot"),
                        rs.getString("unit_snapshot"), rs.getInt("quantity_scale_snapshot"),
                        rs.getBigDecimal("quantity"), rs.getBigDecimal("unit_price"),
                        rs.getBigDecimal("line_total_amount"), rs.getBigDecimal("requested_quantity"),
                        rs.getBigDecimal("approved_quantity"), rs.getBigDecimal("approved_refund_amount"),
                        rs.getBigDecimal("received_quantity"), rs.getBigDecimal("refunded_quantity")))
                .list();
        var incidents = jdbc.sql("""
                SELECT details->>'incident' FROM order_history
                WHERE tenant_id=:tenant AND order_id=:order AND action='RETURN_DISCREPANCY_REPORTED'
                  AND details->'incident'->>'returnId'=cast(:id AS text)
                ORDER BY occurred_at
                """).param("tenant",tenant).param("order",view.orderId()).param("id",view.returnId())
                .query((rs,n) -> objectMapper.readValue(rs.getString(1), ReturnView.Incident.class)).list();
        return new ReturnView(view.returnId(), view.orderId(), view.orderNumber(), view.status(), view.reason(),
                view.refundAmount(), view.currency(), view.paymentId(), view.refundId(), view.refundStatus(),
                view.stockReturnStatus(), view.stockOperationId(), view.requestedBy(), view.approvedBy(),
                view.decidedAt(), view.decisionReason(), view.createdAt(), view.updatedAt(), items, incidents, null,
                view.refundMethod());
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record OrderRow(UUID orderId, String status) {
    }

    private record RequestRow(String status, BigDecimal refundAmount, UUID refundId, String refundStatus,
                              String stockStatus) {
    }

    private record Locked(OrderRow order, RequestRow request) {
    }

    private record SoldLine(UUID orderItemId, String productName, int quantityScale, BigDecimal quantity,
                            BigDecimal lineTotal) {
    }

    private record ItemRow(UUID returnItemId, UUID orderItemId, BigDecimal requestedQuantity,
                           BigDecimal approvedQuantity, BigDecimal receivedQuantity) {
    }

    private record Claim(BigDecimal claimed, BigDecimal approvedQuantity, BigDecimal approvedAmount) {
        static final Claim NONE = new Claim(BigDecimal.ZERO, BigDecimal.ZERO, ZERO_MONEY);
    }

    /** Hashed for RETURN_CREATE: same key + same body replays, a different body is IDEMPOTENCY_KEY_REUSED. */
    record CreatePayload(UUID orderId, String reason, List<Line> lines, String refundMethod) {
    }

    /** Stored in operation_requests.result_data; the view is read fresh on replay. */
    record Created(UUID returnId) {
    }
}
