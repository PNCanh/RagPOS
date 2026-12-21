package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.port.out.ActiveCountLockChecker;
import com.ragpos.inventory_service.application.port.out.OutboxStore;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort.ReceivedLine;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort.ReturnLine;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort.ReturnSnapshot;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import com.ragpos.inventory_service.domain.model.DamageReasonCode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Return receipts (RETURN_IN). Conventions follow {@link JdbcVoucherStore}/{@link JdbcReservationStore}: balances locked
 * by product_id ascending FOR UPDATE, version + 1, append-only stock_transactions, outbox in the same transaction.
 * The call to order-service ({@code stock-received}) is the LAST step: any failure rolls the whole receipt back.
 */
@Repository
public class JdbcReturnReceiptStore implements ReturnReceiptStore {

	public static final String OP_RETURN_IN = "RETURN_IN";
	private static final String SELF = "inventory-service";
	private static final Set<String> RECEIVABLE = Set.of("APPROVED", "PROCESSING");

	private final JdbcClient jdbc;
	private final IdempotencyService idempotency;
	private final ActiveCountLockChecker activeCountLocks;
	private final OutboxStore outboxStore;
	private final ReturnSalesPort sales;
	private final ObjectMapper objectMapper;

	public JdbcReturnReceiptStore(
			JdbcClient jdbc,
			IdempotencyService idempotency,
			ActiveCountLockChecker activeCountLocks,
			OutboxStore outboxStore,
			ReturnSalesPort sales,
			ObjectMapper objectMapper) {
		this.jdbc = jdbc;
		this.idempotency = idempotency;
		this.activeCountLocks = activeCountLocks;
		this.outboxStore = outboxStore;
		this.sales = sales;
		this.objectMapper = objectMapper;
	}

	// ---------------------------------------------------------------- create

	@Override
	@Transactional
	public ReceiptView create(CreateCommand cmd) {
		List<LineInput> lines = cmd.lines().stream()
				.sorted(Comparator.comparing(LineInput::returnItemId))
				.toList();
		HashPayload payload = new HashPayload(cmd.returnId(), cmd.note(), lines.stream()
				.map(l -> new HashLine(l.returnItemId(), l.sellableQuantity().stripTrailingZeros().toPlainString(),
						l.damagedQuantity().stripTrailingZeros().toPlainString(), l.conditionNote(), l.damageReasonCode(), l.damageReasonDetail()))
				.toList());
		// Existing keys keep their original identity. A missing legacy row cannot authorize a new RETURN_IN.
        String operation = jdbc.sql("""
                SELECT operation_type FROM operation_requests
                WHERE tenant_id=:tenant AND operation_type='RETURN_IN' AND request_key=:key
                """).param("tenant",cmd.tenantId()).param("key",cmd.requestKey())
                .query(String.class).optional().orElse("CONFIRM_RETURN_RECEIPT");
        IdempotentRequest request = new IdempotentRequest(cmd.tenantId(), operation, cmd.requestKey(),
				idempotency.hash(cmd.actorUserId(), payload), cmd.actorUserId(), SELF);
		return idempotency.execute(request, ReceiptView.class, operationId -> doCreate(cmd, lines, operationId));
	}

	private ReceiptView doCreate(CreateCommand cmd, List<LineInput> lines, UUID operationId) {
		UUID tenantId = cmd.tenantId();
		// Validate new writes after idempotency lookup so pre-policy damage receipts remain replayable.
        for (LineInput l : lines) {
            if (l.damagedQuantity().signum() > 0 && (l.damageReasonCode() == null ||
                    l.damageReasonCode() == DamageReasonCode.OTHER && l.damageReasonDetail() == null)
                    || l.damagedQuantity().signum() == 0 && (l.damageReasonCode() != null || l.damageReasonDetail() != null)) {
                throw DomainException.badRequest("INVALID_DAMAGE_REASON", "Chọn lý do cho hàng hỏng và mô tả nếu chọn Khác.");
            }
        }
        ReturnSnapshot snapshot = sales.findReturn(tenantId, cmd.returnId())
				.orElseThrow(() -> DomainException.notFound("RETURN_NOT_FOUND", "Không tìm thấy yêu cầu trả hàng."));
		if (!cmd.returnId().equals(snapshot.returnId()) || !RECEIVABLE.contains(snapshot.status())
                || !Boolean.TRUE.equals(snapshot.canReceiveStock())
                || snapshot.stockReturnStatus() == null
                    || !Set.of("PENDING","PARTIAL").contains(snapshot.stockReturnStatus())) {
			throw DomainException.conflict("RETURN_NOT_RECEIVABLE",
					"Yêu cầu trả hàng chưa được duyệt (trạng thái " + snapshot.status() + ").");
		}
		Map<UUID, ReturnLine> allowed = new HashMap<>();
		if (snapshot.items() != null) {
			snapshot.items().forEach(i -> allowed.put(i.returnItemId(), i));
		}
		for (LineInput line : lines) {
			if (!allowed.containsKey(line.returnItemId())) {
				throw DomainException.badRequest("RETURN_ITEM_NOT_FOUND", "Dòng hàng không thuộc yêu cầu trả này.",
						Map.of(line.returnItemId().toString(), "Dòng hàng không thuộc yêu cầu trả này."));
			}
		}

		// Receipts of one return are serialized, so two keys cannot both claim the same remaining quantity.
		jdbc.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(CAST(:lockKey AS text), 0))")
				.param("lockKey", "inventory-return-receipt:" + tenantId + ":" + cmd.returnId())
				.query(Integer.class)
				.single();

		Map<UUID, SaleOut> saleOuts = loadSaleOuts(tenantId, lines.stream()
				.map(l -> allowed.get(l.returnItemId()).orderItemId()).toList());
		for (LineInput line : lines) {
			ReturnLine rl = allowed.get(line.returnItemId());
			SaleOut sale = saleOuts.get(rl.orderItemId());
			if (sale == null) {
				throw DomainException.conflict("SALE_TRANSACTION_NOT_FOUND",
						"Không tìm thấy giao dịch bán gốc trong sổ kho cho " + label(rl) + ".");
			}
			if (!sale.productId().equals(rl.productId()) || !sale.orderId().equals(snapshot.orderId())) {
				throw DomainException.conflict("SALE_TRANSACTION_MISMATCH",
						"Giao dịch bán gốc không khớp sản phẩm hoặc đơn hàng của dòng trả.");
			}
		}

		List<UUID> productIds = lines.stream().map(l -> allowed.get(l.returnItemId()).productId()).distinct().sorted().toList();
		Map<UUID, LockedBalance> balances = lockBalancesOrdered(tenantId, productIds);
		for (UUID productId : productIds) {
			if (!balances.containsKey(productId)) {
				throw DomainException.conflict("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho.");
			}
		}

		Set<UUID> countLocked = activeCountLocks.findActiveCountProductIds(tenantId, productIds);
		if (!countLocked.isEmpty()) {
			Map<String, String> errors = new LinkedHashMap<>();
			countLocked.forEach(p -> errors.put(p.toString(), "Sản phẩm đang trong phiên kiểm kê, không thể nhập kho."));
			throw new DomainException(HttpStatus.CONFLICT, "COUNT_LOCKED",
					"Một hoặc nhiều sản phẩm đang được kiểm kê, chưa thể nhận hàng trả.", errors);
		}

		Map<UUID, BigDecimal> confirmed = confirmedReceived(tenantId, cmd.returnId());
		Map<String, String> quantityErrors = new LinkedHashMap<>();
		Map<String, String> exceedErrors = new LinkedHashMap<>();
		Map<UUID, BigDecimal> used = new HashMap<>();
        Map<UUID, BigDecimal> already = new HashMap<>();
		for (LineInput line : lines) {
			ReturnLine rl = allowed.get(line.returnItemId());
			int scale = balances.get(rl.productId()).quantityScale();
			String key = line.returnItemId().toString();
			if (line.sellableQuantity().stripTrailingZeros().scale() > scale
					|| line.damagedQuantity().stripTrailingZeros().scale() > scale) {
				quantityErrors.put(key, "Số lượng chỉ được có tối đa " + scale + " chữ số thập phân.");
				continue;
			}
			BigDecimal received = line.sellableQuantity().add(line.damagedQuantity());
			if (received.signum() <= 0) {
				quantityErrors.put(key, "Phải nhận ít nhất một đơn vị (còn bán được hoặc hư hỏng).");
				continue;
			}
			BigDecimal alreadyReceived = confirmed.getOrDefault(line.returnItemId(), BigDecimal.ZERO);
            if (line.expectedReceivedQuantity()!=null && line.expectedReceivedQuantity().compareTo(alreadyReceived)!=0) {
                exceedErrors.put(key, "Số đã nhận thay đổi. Tải lại yêu cầu trước khi lập phiếu khác.");
                continue;
            }
            if (rl.receivedQuantity().compareTo(alreadyReceived)>0) {
                exceedErrors.put(key, label(rl) + ": cần đối chiếu số lượng đã nhận với phiếu kho.");
				continue;
			}
			already.put(line.returnItemId(), alreadyReceived);
			SaleOut sale = saleOuts.get(rl.orderItemId());
            BigDecimal prior = used.computeIfAbsent(sale.transactionId(), id -> jdbc.sql("""
                    SELECT coalesce(sum(i.received_quantity),0) FROM return_receipt_items i
                    JOIN return_receipts h USING(tenant_id,receipt_id)
                    WHERE i.tenant_id=:tenant AND i.sale_transaction_id=:sale AND h.status='CONFIRMED'
                    """).param("tenant",tenantId).param("sale",id).query(BigDecimal.class).single());
            BigDecimal remaining = rl.approvedQuantity().subtract(alreadyReceived).min(sale.sold().subtract(prior));
            used.put(sale.transactionId(),prior.add(received));
			if (received.compareTo(remaining) > 0) {
                exceedErrors.put("remainingAllowed",remaining.max(BigDecimal.ZERO).toPlainString());
				exceedErrors.put(key, label(rl) + ": còn được nhận " + remaining.max(BigDecimal.ZERO).stripTrailingZeros().toPlainString()
						+ (rl.unitCode() == null ? "" : " " + rl.unitCode()) + ".");
			}
		}
		if (!quantityErrors.isEmpty()) {
			throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng nhận không hợp lệ.", quantityErrors);
		}
		if (!exceedErrors.isEmpty()) {
			throw new DomainException(HttpStatus.CONFLICT, "RECEIVED_EXCEEDS_APPROVED",
					"Số lượng nhận vượt số lượng được duyệt trả.", exceedErrors);
		}

		UUID receiptId = jdbc.sql("""
				INSERT INTO return_receipts (tenant_id, return_id, order_id, status, received_by, received_at, note)
				VALUES (:tenantId, :returnId, :orderId, 'CONFIRMED', :actor, now(), :note)
				RETURNING receipt_id
				""")
				.param("tenantId", tenantId)
				.param("returnId", cmd.returnId())
				.param("orderId", snapshot.orderId())
				.param("actor", cmd.actorUserId())
				.param("note", cmd.note())
				.query(UUID.class)
				.single();

		// Ascending product id, so the ledger writes follow the same order as the row locks.
		List<LineInput> ordered = lines.stream()
				.sorted(Comparator.comparing((LineInput l) -> allowed.get(l.returnItemId()).productId())
						.thenComparing(LineInput::returnItemId))
				.toList();
		Map<UUID, BigDecimal> onHand = new HashMap<>();
		balances.forEach((p, b) -> onHand.put(p, b.onHand()));
		int movements = 0;
		for (LineInput line : ordered) {
			ReturnLine rl = allowed.get(line.returnItemId());
			UUID productId = rl.productId();
			SaleOut sale = saleOuts.get(rl.orderItemId());
			BigDecimal received = line.sellableQuantity().add(line.damagedQuantity());
			UUID receiptItemId = jdbc.sql("""
					INSERT INTO return_receipt_items (
					    tenant_id, receipt_id, order_id, order_item_id, return_item_id, product_id,
					    sale_transaction_id, received_quantity, sellable_quantity, damaged_quantity, condition_note, damage_reason_code, damage_reason_detail
					)
					VALUES (
					    :tenantId, :receiptId, :orderId, :orderItemId, :returnItemId, :productId,
					    :saleTx, :received, :sellable, :damaged, :conditionNote, :reason, :detail
					)
					RETURNING receipt_item_id
					""")
					.param("tenantId", tenantId)
					.param("receiptId", receiptId)
					.param("orderId", snapshot.orderId())
					.param("orderItemId", rl.orderItemId())
					.param("returnItemId", line.returnItemId())
					.param("productId", productId)
					.param("saleTx", sale.transactionId())
					.param("received", received)
					.param("sellable", line.sellableQuantity())
					.param("damaged", line.damagedQuantity())
					.param("conditionNote", line.conditionNote())
                    .param("reason",line.damageReasonCode()==null ? null : line.damageReasonCode().name())
                    .param("detail",line.damageReasonDetail())
					.query(UUID.class)
					.single();
			if (line.sellableQuantity().signum() > 0) {
				BigDecimal beforeS = onHand.get(productId);
				BigDecimal afterS = beforeS.add(line.sellableQuantity());
				if (afterS.compareTo(InventoryRules.MAX_NUMERIC_18_3) > 0) {
					throw DomainException.unprocessable("QUANTITY_OUT_OF_RANGE",
							"Số dư sau nhập vượt quá giới hạn lưu trữ NUMERIC(18,3).");
				}
				BigDecimal reserved = balances.get(productId).reserved();
				jdbc.sql("""
						UPDATE inventory_balances
						SET on_hand_quantity = :afterS, version = version + 1, updated_at = now()
						WHERE tenant_id = :tenantId AND product_id = :productId
						""")
						.param("afterS", afterS)
						.param("tenantId", tenantId)
						.param("productId", productId)
						.update();
				jdbc.sql("""
						INSERT INTO stock_transactions (
						    tenant_id, product_id, movement_type, quantity_delta,
						    on_hand_before, on_hand_after, reserved_before, reserved_after,
						    order_id, order_item_id, receipt_item_id,
						    operation_id, actor_user_id, source_service, reason, occurred_at
						)
						VALUES (
						    :tenantId, :productId, 'RETURN_IN', :delta,
						    :beforeS, :afterS, :reserved, :reserved,
						    :orderId, :orderItemId, :receiptItemId,
						    :operationId, :actor, :source, :reason, now()
						)
						""")
						.param("tenantId", tenantId)
						.param("productId", productId)
						.param("delta", line.sellableQuantity())
						.param("beforeS", beforeS)
						.param("afterS", afterS)
						.param("reserved", reserved)
						.param("orderId", snapshot.orderId())
						.param("orderItemId", rl.orderItemId())
						.param("receiptItemId", receiptItemId)
						.param("operationId", operationId)
						.param("actor", cmd.actorUserId())
						.param("source", SELF)
						.param("reason", "Nhận hàng trả đơn " + (snapshot.orderNumber() == null ? snapshot.orderId() : snapshot.orderNumber())
								+ (line.conditionNote() == null ? "" : " - " + line.conditionNote()))
						.update();
				onHand.put(productId, afterS);
				movements++;
			}
		}

		if (movements > 0) {
			Map<String, Object> outbox = new LinkedHashMap<>();
			outbox.put("tenantId", tenantId);
			outbox.put("receiptId", receiptId);
			outbox.put("returnId", cmd.returnId());
			outbox.put("orderId", snapshot.orderId());
			outbox.put("movementType", "RETURN_IN");
			outbox.put("lineCount", movements);
			outboxStore.enqueue(tenantId, "STOCK_BALANCE_CHANGED", 1, "RETURN_RECEIPT", receiptId,
					objectMapper.writeValueAsString(outbox));
		}

		ReceiptView view = find(tenantId, receiptId).orElseThrow();
		view = new ReceiptView(view.receiptId(), view.returnId(), view.orderId(), view.status(), view.receivedBy(),
				view.receivedAt(), view.note(), operationId, view.createdAt(), view.items(), snapshot.orderNumber());

		// Sales accepts monotonic cumulative quantities, including fully damaged items.
		List<ReceivedLine> cumulative = ordered.stream()
				.map(l -> new ReceivedLine(l.returnItemId(),
						already.get(l.returnItemId()).add(l.sellableQuantity()).add(l.damagedQuantity())))
				.toList();
		if (lines.stream().anyMatch(line -> line.damagedQuantity().signum()>0)) {
            String json = objectMapper.writeValueAsString(Map.of("receipt",view,"products",allowed));
            jdbc.sql("""
                    INSERT INTO inventory_alerts(tenant_id,alert_type,source_operation_id,actor_user_id,reference_type,
                        reference_id,title,payload,summary_payload)
                    VALUES(:tenant,'RETURN_DAMAGED',:op,:actor,'RETURN_RECEIPT',:id,'Hàng trả bị hỏng',
                        cast(:json as jsonb),cast(:json as jsonb))
                    """).param("tenant",tenantId).param("op",operationId).param("actor",cmd.actorUserId())
                    .param("id",receiptId).param("json",json).update();
        }
        outboxStore.enqueue(tenantId,"RETURN_RECEIPT_CONFIRMED",1,"RETURN_RECEIPT",receiptId,
                    objectMapper.writeValueAsString(Map.of("actorId",cmd.actorUserId(),"returnId",cmd.returnId(),
                            "operationId",operationId,"lines",cumulative)));
        return view;
	}

	// ---------------------------------------------------------------- read

	@Override
	public Optional<ReceiptView> find(UUID tenantId, UUID receiptId) {
		return jdbc.sql("""
				SELECT r.receipt_id, r.return_id, r.order_id, r.status, r.received_by, r.received_at, r.note, r.created_at,
				       op.operation_id, op.order_number
                FROM return_receipts r
                LEFT JOIN LATERAL (
                    SELECT o.operation_id, o.result_data ->> 'orderNumber' AS order_number
                    FROM operation_requests o
                    WHERE o.tenant_id = r.tenant_id AND o.operation_type IN ('RETURN_IN','CONFIRM_RETURN_RECEIPT')
                      AND o.result_data ->> 'receiptId' = r.receipt_id::text LIMIT 1
                ) op ON true
				WHERE r.tenant_id = :tenantId AND r.receipt_id = :receiptId
				""")
				.param("tenantId", tenantId)
				.param("receiptId", receiptId)
				.query((rs, n) -> header(rs))
				.optional()
				.map(h -> withItems(tenantId, h));
	}

	@Override
	public List<ReceiptView> list(UUID tenantId, UUID returnId, int limit) {
        return search(tenantId,returnId,"",0,limit);
    }

    @Override
    public List<ReceiptView> page(UUID tenant, String query, int page, int size) {
        return search(tenant,null,query,(long)page*size,size);
    }

    private List<ReceiptView> search(UUID tenantId,UUID returnId,String query,long offset,int limit) {
		return jdbc.sql("""
				SELECT r.receipt_id, r.return_id, r.order_id, r.status, r.received_by, r.received_at, r.note, r.created_at,
				       op.operation_id, op.order_number
                FROM return_receipts r
                LEFT JOIN LATERAL (
                    SELECT o.operation_id, o.result_data ->> 'orderNumber' AS order_number
                    FROM operation_requests o
                    WHERE o.tenant_id = r.tenant_id AND o.operation_type IN ('RETURN_IN','CONFIRM_RETURN_RECEIPT')
                      AND o.result_data ->> 'receiptId' = r.receipt_id::text LIMIT 1
                ) op ON true
				WHERE r.tenant_id = :tenantId AND (CAST(:returnId AS uuid) IS NULL OR r.return_id = CAST(:returnId AS uuid))
				  AND (:q='' OR strpos(r.receipt_id::text,:q)>0 OR strpos(r.return_id::text,:q)>0
                       OR strpos(r.order_id::text,:q)>0 OR strpos(lower(op.order_number),:q)>0)
                ORDER BY r.created_at DESC, r.receipt_id
                LIMIT :limit OFFSET :offset
				""")
				.param("tenantId", tenantId)
				.param("returnId", returnId)
				.param("limit", limit).param("q",query).param("offset",offset)
				.query((rs, n) -> header(rs))
				.list().stream().map(h -> withItems(tenantId, h)).toList();
	}

	private static ReceiptView header(java.sql.ResultSet rs) throws java.sql.SQLException {
		return new ReceiptView(
				rs.getObject("receipt_id", UUID.class), rs.getObject("return_id", UUID.class),
				rs.getObject("order_id", UUID.class), rs.getString("status"), rs.getObject("received_by", UUID.class),
				toInstant(rs.getTimestamp("received_at")), rs.getString("note"), rs.getObject("operation_id", UUID.class),
				toInstant(rs.getTimestamp("created_at")), List.of(), rs.getString("order_number"));
	}

	private ReceiptView withItems(UUID tenantId, ReceiptView h) {
		List<ReceiptItemView> items = jdbc.sql("""
				SELECT receipt_item_id, return_item_id, order_item_id, product_id, sale_transaction_id,
				       received_quantity, sellable_quantity, damaged_quantity, condition_note, damage_reason_code, damage_reason_detail
				FROM return_receipt_items
				WHERE tenant_id = :tenantId AND receipt_id = :receiptId
				ORDER BY product_id ASC, return_item_id ASC
				""")
				.param("tenantId", tenantId)
				.param("receiptId", h.receiptId())
				.query((rs, n) -> new ReceiptItemView(
						rs.getObject("receipt_item_id", UUID.class), rs.getObject("return_item_id", UUID.class),
						rs.getObject("order_item_id", UUID.class), rs.getObject("product_id", UUID.class),
						rs.getObject("sale_transaction_id", UUID.class), rs.getBigDecimal("received_quantity"),
						rs.getBigDecimal("sellable_quantity"), rs.getBigDecimal("damaged_quantity"),
						rs.getString("condition_note"), rs.getString("damage_reason_code")==null ? null :
                        DamageReasonCode.valueOf(rs.getString("damage_reason_code")),rs.getString("damage_reason_detail")))
				.list();
		return new ReceiptView(h.receiptId(), h.returnId(), h.orderId(), h.status(), h.receivedBy(), h.receivedAt(),
				h.note(), h.stockOperationId(), h.createdAt(), items, h.orderNumber());
	}

	@Override
    public Link link(UUID tenant, UUID incident, UUID actor, boolean owner) {
        return jdbc.sql("""
                SELECT i.receipt_id,i.product_id,c.count_id,c.delta_quantity,a.adjustment_id,a.status AS adjustment_status
                FROM return_discrepancy_incidents i LEFT JOIN stock_counts c
                  ON c.tenant_id=i.tenant_id AND c.product_id=i.product_id AND c.count_id=i.linked_count_id
                  AND c.source_incident_id=i.incident_id AND (:owner OR c.counted_by=:actor)
                LEFT JOIN stock_adjustment_requests a ON a.tenant_id=c.tenant_id AND a.count_id=c.count_id
                WHERE i.tenant_id=:tenant AND i.incident_id=:incident
                """).param("tenant",tenant).param("incident",incident).param("actor",actor).param("owner",owner)
                .query(Link.class).optional().orElseThrow(() -> DomainException.notFound("INCIDENT_NOT_FOUND","Không tìm thấy sự cố."));
    }

    @Override
    public Source source(UUID tenant, UUID id) {
        var snapshot = sales.findReturn(tenant,id).orElseThrow(() ->
                DomainException.notFound("RETURN_NOT_FOUND","Không tìm thấy yêu cầu trả hàng."));
        boolean eligible = Boolean.TRUE.equals(snapshot.canReceiveStock()) && RECEIVABLE.contains(snapshot.status())
                && ("PENDING".equals(snapshot.stockReturnStatus()) || "PARTIAL".equals(snapshot.stockReturnStatus()));
        var items = new java.util.ArrayList<SourceLine>();
        boolean pending = false;
        for (var line : snapshot.items()) {
            var row = jdbc.sql("""
                    SELECT b.quantity_scale,abs(s.quantity_delta)-coalesce(sum(i.received_quantity),0) AS available,
                        coalesce(sum(i.sellable_quantity) FILTER(WHERE i.return_item_id=:item),0) AS good,
                        coalesce(sum(i.damaged_quantity) FILTER(WHERE i.return_item_id=:item),0) AS bad
                    FROM stock_transactions s JOIN inventory_balances b USING(tenant_id,product_id)
                    LEFT JOIN (SELECT i.* FROM return_receipt_items i JOIN return_receipts h USING(tenant_id,receipt_id)
                               WHERE h.status='CONFIRMED') i ON i.tenant_id=s.tenant_id AND i.sale_transaction_id=s.transaction_id
                    WHERE s.tenant_id=:tenant AND s.order_id=:order AND s.order_item_id=:sold
                      AND s.product_id=:product AND s.movement_type='SALE_OUT'
                    GROUP BY b.quantity_scale,s.quantity_delta
                    """).param("tenant",tenant).param("order",snapshot.orderId()).param("sold",line.orderItemId())
                    .param("product",line.productId()).param("item",line.returnItemId()).query((rs,n)->{
                        BigDecimal good=rs.getBigDecimal("good"), bad=rs.getBigDecimal("bad"), total=good.add(bad);
                        BigDecimal left=line.approvedQuantity().subtract(total).min(rs.getBigDecimal("available")).max(BigDecimal.ZERO);
                        return new SourceLine(line.returnItemId(),line.productId(),line.productName(),line.unitCode(),
                                rs.getInt("quantity_scale"),line.approvedQuantity(),total,good,bad,
                                eligible && total.compareTo(line.receivedQuantity())>=0 ? left : BigDecimal.ZERO);
                    }).optional().orElseThrow(() -> DomainException.conflict("SALE_TRANSACTION_NOT_FOUND","Không tìm thấy giao dịch bán gốc."));
            pending |= row.receivedQuantity().compareTo(line.receivedQuantity())>0;
            items.add(row);
        }
        return new Source(id,snapshot.orderId(),snapshot.orderNumber(),snapshot.refundStatus(),
                eligible && items.stream().anyMatch(l->l.remainingAllowed().signum()>0),pending,items);
    }

    @Override
    public List<Incident> incidents(UUID tenant, UUID receipt) {
        return jdbc.sql("""
                SELECT incident_id,receipt_id,receipt_item_id,product_id,discrepancy_type AS type,description,linked_count_id
                FROM return_discrepancy_incidents WHERE tenant_id=:tenant AND receipt_id=:receipt ORDER BY reported_at
                """).param("tenant",tenant).param("receipt",receipt).query(Incident.class).list();
    }

    @Override
    @Transactional
    public Incident report(UUID tenant, UUID actor, String key, UUID receipt, Report input) {
        var req = new IdempotentRequest(tenant,"REPORT_RETURN_DISCREPANCY",key,
                idempotency.hash(actor,List.of(receipt,input)),actor,SELF);
        return idempotency.execute(req,Incident.class, op -> {
            UUID id = jdbc.sql("""
                    INSERT INTO return_discrepancy_incidents(tenant_id,receipt_id,receipt_item_id,product_id,
                        order_id,return_id,discrepancy_type,description,reported_by)
                    SELECT tenant_id,receipt_id,i.receipt_item_id,i.product_id,h.order_id,h.return_id,:type,:detail,:actor
                    FROM return_receipts h JOIN return_receipt_items i USING(tenant_id,receipt_id)
                    WHERE tenant_id=:tenant AND receipt_id=:receipt AND i.receipt_item_id=:item AND h.status='CONFIRMED'
                    ON CONFLICT DO NOTHING RETURNING incident_id
                    """).param("type",input.type().name()).param("detail",input.description()).param("actor",actor)
                    .param("tenant",tenant).param("receipt",receipt).param("item",input.receiptItemId())
                    .query(UUID.class).optional().orElseThrow(() ->
                            DomainException.conflict("INVALID_OR_DUPLICATE_INCIDENT","Dòng không hợp lệ hoặc đã báo sự cố này."));
            var incident = incidents(tenant,receipt).stream().filter(x -> id.equals(x.incidentId())).findFirst().orElseThrow();
            var original = find(tenant,receipt).orElseThrow();
            String json = objectMapper.writeValueAsString(Map.of("incident",incident,"actorId",actor,
                    "returnId",original.returnId(),"orderId",original.orderId()));
            jdbc.sql("""
                    INSERT INTO inventory_alerts(tenant_id,alert_type,source_operation_id,actor_user_id,reference_type,
                            reference_id,title,payload,summary_payload)
                    VALUES(:tenant,'RETURN_DISCREPANCY',:op,:actor,'RETURN_RECEIPT',:receipt,'Sai lệch nhận trả',
                            cast(:json as jsonb),cast(:json as jsonb))
                    """).param("tenant",tenant).param("op",op).param("actor",actor)
                    .param("receipt",receipt).param("json",json).update();
            outboxStore.enqueue(tenant,"RETURN_DISCREPANCY_REPORTED",1,"RETURN_INCIDENT",id,json);
            return incident;
        });
    }

    // ---------------------------------------------------------------- helpers

	private Map<UUID, SaleOut> loadSaleOuts(UUID tenantId, List<UUID> orderItemIds) {
		Map<UUID, SaleOut> map = new HashMap<>();
		jdbc.sql("""
				SELECT order_item_id, transaction_id, product_id, order_id, abs(quantity_delta) AS sold
				FROM stock_transactions
				WHERE tenant_id = :tenantId AND movement_type = 'SALE_OUT' AND order_item_id IN (:ids) ORDER BY transaction_id FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("ids", orderItemIds)
				.query((rs, n) -> new SaleOut(rs.getObject("order_item_id", UUID.class),
						rs.getObject("transaction_id", UUID.class), rs.getObject("product_id", UUID.class),
						rs.getObject("order_id", UUID.class), rs.getBigDecimal("sold")))
				.list()
				.forEach(s -> map.put(s.orderItemId(), s));
		return map;
	}

	/** Quantity already received per return line from confirmed receipts (guards against a stale order snapshot). */
	private Map<UUID, BigDecimal> confirmedReceived(UUID tenantId, UUID returnId) {
		Map<UUID, BigDecimal> map = new HashMap<>();
		jdbc.sql("""
				SELECT i.return_item_id, SUM(i.received_quantity) AS received
				FROM return_receipt_items i
				JOIN return_receipts r ON r.tenant_id = i.tenant_id AND r.receipt_id = i.receipt_id
				WHERE r.tenant_id = :tenantId AND r.return_id = :returnId AND r.status = 'CONFIRMED'
				GROUP BY i.return_item_id
				""")
				.param("tenantId", tenantId)
				.param("returnId", returnId)
				.query((rs, n) -> Map.entry(rs.getObject("return_item_id", UUID.class), rs.getBigDecimal("received")))
				.list()
				.forEach(e -> map.put(e.getKey(), e.getValue()));
		return map;
	}

	/** Same statement as {@link JdbcVoucherStore}: deterministic product_id ascending row locks. */
	private Map<UUID, LockedBalance> lockBalancesOrdered(UUID tenantId, List<UUID> productIds) {
		Map<UUID, LockedBalance> map = new LinkedHashMap<>();
		if (productIds.isEmpty()) {
			return map;
		}
		jdbc.sql("""
				SELECT product_id, on_hand_quantity, reserved_quantity, quantity_scale
				FROM inventory_balances
				WHERE tenant_id = :tenantId AND product_id IN (:ids)
				ORDER BY product_id ASC
				FOR UPDATE
				""")
				.param("tenantId", tenantId)
				.param("ids", productIds)
				.query((rs, n) -> Map.entry(rs.getObject("product_id", UUID.class),
						new LockedBalance(rs.getBigDecimal("on_hand_quantity"), rs.getBigDecimal("reserved_quantity"),
								rs.getInt("quantity_scale"))))
				.list()
				.forEach(e -> map.put(e.getKey(), e.getValue()));
		return map;
	}

	private static String label(ReturnLine line) {
		return line.productName() == null ? line.productId().toString() : line.productName();
	}

	private static Instant toInstant(Timestamp ts) {
		return ts == null ? null : ts.toInstant();
	}

	private record SaleOut(UUID orderItemId, UUID transactionId, UUID productId, UUID orderId, BigDecimal sold) {
	}

	private record LockedBalance(BigDecimal onHand, BigDecimal reserved, int quantityScale) {
	}

	record HashLine(UUID returnItemId, String sellable, String damaged, String conditionNote, DamageReasonCode reason, String detail) {
	}

	record HashPayload(UUID returnId, String note, List<HashLine> lines) {
	}
}
