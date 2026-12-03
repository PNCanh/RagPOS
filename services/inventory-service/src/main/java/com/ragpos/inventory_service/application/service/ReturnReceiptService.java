package com.ragpos.inventory_service.application.service;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.adapter.out.persistence.entity.InventoryBalanceEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.ReturnReceiptEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.ReturnReceiptItemEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockTransactionEntity;
import com.ragpos.inventory_service.adapter.out.persistence.repository.InventoryBalanceRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.ReturnReceiptItemRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.ReturnReceiptRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockTransactionRepository;
import com.ragpos.inventory_service.application.port.in.ReturnReceiptUseCase;
import com.ragpos.inventory_service.application.port.out.SalesPort;
import com.ragpos.inventory_service.application.port.out.SalesPort.ReceivedLine;
import com.ragpos.inventory_service.application.port.out.SalesPort.ReturnLine;
import com.ragpos.inventory_service.application.port.out.SalesPort.ReturnSnapshot;
import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.ReturnReceiptView;
import com.ragpos.inventory_service.domain.model.MovementType;
import com.ragpos.inventory_service.domain.model.ReceiptStatus;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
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
 * FR-INV10. A receipt is drafted against an approved Sales return and confirmed once the goods are counted: the
 * sellable part re-enters S as RETURN_IN rows (one operation_requests id per receipt), damaged goods are recorded but
 * never stocked, and Sales is told the cumulative quantities received so it can close the return.
 */
@Service
public class ReturnReceiptService implements ReturnReceiptUseCase {

    private static final String SOURCE_SERVICE = "inventory-service";
    private static final String OP_RETURN_IN = "RETURN_IN";
    private static final Set<String> RECEIVABLE = Set.of("APPROVED", "PROCESSING");

    private final ReturnReceiptRepository receipts;
    private final ReturnReceiptItemRepository receiptItems;
    private final InventoryBalanceRepository balances;
    private final StockTransactionRepository transactions;
    private final IdempotencyService idempotency;
    private final SalesPort sales;

    public ReturnReceiptService(ReturnReceiptRepository receipts, ReturnReceiptItemRepository receiptItems,
                                InventoryBalanceRepository balances, StockTransactionRepository transactions,
                                IdempotencyService idempotency, SalesPort sales) {
        this.receipts = receipts;
        this.receiptItems = receiptItems;
        this.balances = balances;
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.sales = sales;
    }

    @Override
    @Transactional
    public ReturnReceiptView create(UUID tenantId, UUID actorUserId, UUID returnId, String note, List<ReceiptLine> lines) {
        if (lines == null || lines.isEmpty()) {
            throw DomainException.badRequest("RECEIPT_LINES_REQUIRED", "Chọn ít nhất một dòng hàng để nhận.");
        }
        ReturnSnapshot snapshot = requireReceivable(tenantId, returnId);
        Map<UUID, ReturnLine> allowed = byReturnItem(snapshot);
        Map<UUID, BigDecimal> drafted = draftedQuantities(tenantId, returnId);

        ReturnReceiptEntity receipt = new ReturnReceiptEntity();
        receipt.setTenantId(tenantId);
        receipt.setReturnId(returnId);
        receipt.setOrderId(snapshot.orderId());
        receipt.setReceivedBy(actorUserId);
        receipt.setNote(note == null || note.isBlank() ? null : note.trim());
        receipt = receipts.saveAndFlush(receipt);

        List<ReturnReceiptItemEntity> items = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        for (ReceiptLine line : lines) {
            ReturnLine returnLine = allowed.get(line.returnItemId());
            if (returnLine == null) {
                throw DomainException.badRequest("RETURN_ITEM_NOT_FOUND", "Dòng hàng không thuộc yêu cầu trả này.");
            }
            if (!seen.add(line.returnItemId())) {
                throw DomainException.badRequest("RETURN_ITEM_DUPLICATED", "Mỗi dòng hàng chỉ được nhận một lần trong một phiếu.");
            }
            InventoryBalanceEntity balance = balances.findByTenantIdAndProductId(tenantId, returnLine.productId())
                    .orElseThrow(() -> DomainException.notFound("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho."));
            BigDecimal sellable = scaled(line.sellableQuantity(), balance);
            BigDecimal damaged = scaled(line.damagedQuantity(), balance);
            BigDecimal received = sellable.add(damaged);
            if (received.signum() <= 0) {
                throw DomainException.badRequest("INVALID_QUANTITY", "Phải nhận ít nhất một đơn vị (còn bán được hoặc hư hỏng).");
            }
            BigDecimal remaining = remaining(returnLine).subtract(drafted.getOrDefault(line.returnItemId(), BigDecimal.ZERO));
            if (received.compareTo(remaining) > 0) {
                throw exceeds(returnLine, remaining);
            }
            StockTransactionEntity sale = transactions.findByTenantIdAndOrderItemIdAndMovementType(tenantId, returnLine.orderItemId(), MovementType.SALE_OUT)
                    .orElseThrow(() -> DomainException.conflict("SALE_TRANSACTION_NOT_FOUND",
                            "Không tìm thấy giao dịch bán gốc trong sổ kho cho " + returnLine.productName() + "."));
            if (!sale.getProductId().equals(returnLine.productId())) {
                throw DomainException.conflict("SALE_TRANSACTION_MISMATCH", "Giao dịch bán gốc không khớp sản phẩm của dòng trả.");
            }
            ReturnReceiptItemEntity item = new ReturnReceiptItemEntity();
            item.setTenantId(tenantId);
            item.setReceiptId(receipt.getReceiptId());
            item.setOrderId(snapshot.orderId());
            item.setOrderItemId(returnLine.orderItemId());
            item.setReturnItemId(returnLine.returnItemId());
            item.setProductId(returnLine.productId());
            item.setSaleTransactionId(sale.getTransactionId());
            item.setReceivedQuantity(received);
            item.setSellableQuantity(sellable);
            item.setDamagedQuantity(damaged);
            item.setConditionNote(line.conditionNote() == null || line.conditionNote().isBlank() ? null : line.conditionNote().trim());
            items.add(item);
        }
        items = receiptItems.saveAllAndFlush(items);
        return ReturnReceiptView.of(receipt, items, null);
    }

    @Override
    @Transactional
    public ReturnReceiptView confirm(UUID tenantId, UUID actorUserId, UUID receiptId) {
        ReturnReceiptEntity receipt = receipts.lockByTenantIdAndReceiptId(tenantId, receiptId)
                .orElseThrow(() -> DomainException.notFound("RECEIPT_NOT_FOUND", "Không tìm thấy phiếu nhận hàng trả."));
        List<ReturnReceiptItemEntity> items = receiptItems.findByTenantIdAndReceiptIdOrderByProductIdAsc(tenantId, receiptId);
        if (receipt.getStatus() == ReceiptStatus.CONFIRMED) {
            return view(receipt, items);
        }
        ReturnSnapshot snapshot = requireReceivable(tenantId, receipt.getReturnId());
        Map<UUID, ReturnLine> allowed = byReturnItem(snapshot);
        Map<UUID, BigDecimal> cumulative = new LinkedHashMap<>();
        for (ReturnReceiptItemEntity item : items) {
            ReturnLine returnLine = allowed.get(item.getReturnItemId());
            if (returnLine == null) {
                throw DomainException.conflict("RETURN_ITEM_NOT_FOUND", "Dòng hàng không còn thuộc yêu cầu trả này.");
            }
            if (item.getReceivedQuantity().compareTo(remaining(returnLine)) > 0) {
                throw exceeds(returnLine, remaining(returnLine));
            }
            cumulative.put(item.getReturnItemId(), returnLine.receivedQuantity().add(item.getReceivedQuantity()));
        }
        IdempotentRequest request = new IdempotentRequest(tenantId, OP_RETURN_IN, "receipt:" + receiptId,
                idempotency.hash(actorUserId, new ConfirmHash(receiptId)), actorUserId, SOURCE_SERVICE);
        return idempotency.execute(request, ReturnReceiptView.class, operationId -> {
            Instant now = Instant.now();
            for (ReturnReceiptItemEntity item : items) { // ascending product id: same lock order as every other movement
                if (item.getSellableQuantity().signum() <= 0) {
                    continue;
                }
                InventoryBalanceEntity balance = balances.lockByTenantIdAndProductId(tenantId, item.getProductId())
                        .orElseThrow(() -> DomainException.notFound("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho."));
                BigDecimal onHandBefore = balance.getOnHandQuantity();
                BigDecimal reserved = balance.getReservedQuantity();
                BigDecimal onHandAfter = onHandBefore.add(item.getSellableQuantity());
                balance.setOnHandQuantity(onHandAfter);
                balance.setVersion(balance.getVersion() + 1);
                balances.saveAndFlush(balance);

                StockTransactionEntity ledger = new StockTransactionEntity();
                ledger.setTenantId(tenantId);
                ledger.setProductId(item.getProductId());
                ledger.setMovementType(MovementType.RETURN_IN);
                ledger.setQuantityDelta(item.getSellableQuantity());
                ledger.setOnHandBefore(onHandBefore);
                ledger.setOnHandAfter(onHandAfter);
                ledger.setReservedBefore(reserved);
                ledger.setReservedAfter(reserved);
                ledger.setOrderId(item.getOrderId());
                ledger.setOrderItemId(item.getOrderItemId());
                ledger.setReceiptItemId(item.getReceiptItemId());
                ledger.setOperationId(operationId);
                ledger.setActorUserId(actorUserId);
                ledger.setSourceService(SOURCE_SERVICE);
                ledger.setReason("Nhận hàng trả đơn " + snapshot.orderNumber()
                        + (item.getConditionNote() == null ? "" : " – " + item.getConditionNote()));
                ledger.setOccurredAt(now);
                transactions.saveAndFlush(ledger);
            }
            receipt.setStatus(ReceiptStatus.CONFIRMED);
            receipt.setReceivedAt(now);
            receipt.setReceivedBy(actorUserId);
            receipts.saveAndFlush(receipt);
            // Last, so a Sales failure rolls the receipt and the stock back; Sales' side is idempotent (cumulative).
            sales.reportStockReceived(tenantId, actorUserId, snapshot.returnId(),
                    cumulative.entrySet().stream().map(e -> new ReceivedLine(e.getKey(), e.getValue())).toList(), operationId);
            return ReturnReceiptView.of(receipt, items, operationId);
        });
    }

    @Override
    @Transactional(readOnly = true)
    public ReturnReceiptView get(UUID tenantId, UUID receiptId) {
        ReturnReceiptEntity receipt = receipts.findByTenantIdAndReceiptId(tenantId, receiptId)
                .orElseThrow(() -> DomainException.notFound("RECEIPT_NOT_FOUND", "Không tìm thấy phiếu nhận hàng trả."));
        return view(receipt, receiptItems.findByTenantIdAndReceiptIdOrderByProductIdAsc(tenantId, receiptId));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<ReturnReceiptView> list(UUID tenantId, UUID returnId, int page, int size) {
        PageRequest pageable = PageRequest.of(Math.max(page, 0), size <= 0 ? 20 : Math.min(size, 100));
        var result = returnId == null ? receipts.findByTenantIdOrderByCreatedAtDesc(tenantId, pageable)
                : receipts.findByTenantIdAndReturnIdOrderByCreatedAtDesc(tenantId, returnId, pageable);
        return PageResult.from(result, r -> view(r, receiptItems.findByTenantIdAndReceiptIdOrderByProductIdAsc(tenantId, r.getReceiptId())));
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    private ReturnSnapshot requireReceivable(UUID tenantId, UUID returnId) {
        ReturnSnapshot snapshot = sales.findReturn(tenantId, returnId)
                .orElseThrow(() -> DomainException.notFound("RETURN_NOT_FOUND", "Không tìm thấy yêu cầu trả hàng."));
        if (!RECEIVABLE.contains(snapshot.status())) {
            throw DomainException.conflict("RETURN_NOT_RECEIVABLE", "Yêu cầu trả hàng chưa được duyệt hoặc đã nhận đủ hàng.");
        }
        return snapshot;
    }

    private static Map<UUID, ReturnLine> byReturnItem(ReturnSnapshot snapshot) {
        return snapshot.items() == null ? Map.of()
                : snapshot.items().stream().collect(Collectors.toMap(ReturnLine::returnItemId, Function.identity()));
    }

    private static BigDecimal remaining(ReturnLine line) {
        BigDecimal received = line.receivedQuantity() == null ? BigDecimal.ZERO : line.receivedQuantity();
        return line.approvedQuantity().subtract(received);
    }

    private static DomainException exceeds(ReturnLine line, BigDecimal remaining) {
        return new DomainException(HttpStatus.CONFLICT, "RECEIVED_EXCEEDS_APPROVED", "Số lượng nhận vượt số lượng được duyệt trả.",
                Map.of(line.returnItemId().toString(), line.productName() + ": còn được nhận "
                        + remaining.max(BigDecimal.ZERO).stripTrailingZeros().toPlainString() + " " + line.unitCode()));
    }

    private static BigDecimal scaled(BigDecimal raw, InventoryBalanceEntity balance) {
        if (raw == null) {
            return BigDecimal.ZERO.setScale(balance.getQuantityScale());
        }
        if (raw.signum() < 0) {
            throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng không được âm.");
        }
        BigDecimal quantity = MoneyMath.quantity(raw, balance.getQuantityScale());
        if (quantity.compareTo(raw) != 0) {
            throw DomainException.badRequest("INVALID_QUANTITY",
                    "Số lượng vượt quá độ chính xác của đơn vị tính (" + balance.getQuantityScale() + " chữ số thập phân).");
        }
        return quantity;
    }

    /** Quantities on other DRAFT receipts of the return, so two drafts cannot claim the same goods. */
    private Map<UUID, BigDecimal> draftedQuantities(UUID tenantId, UUID returnId) {
        List<UUID> drafts = receipts.findByTenantIdAndReturnIdAndStatus(tenantId, returnId, ReceiptStatus.DRAFT).stream()
                .map(ReturnReceiptEntity::getReceiptId).toList();
        Map<UUID, BigDecimal> totals = new HashMap<>();
        if (drafts.isEmpty()) {
            return totals;
        }
        for (ReturnReceiptItemEntity item : receiptItems.findByTenantIdAndReceiptIdIn(tenantId, drafts)) {
            totals.merge(item.getReturnItemId(), item.getReceivedQuantity(), BigDecimal::add);
        }
        return totals;
    }

    private ReturnReceiptView view(ReturnReceiptEntity receipt, List<ReturnReceiptItemEntity> items) {
        UUID operationId = null;
        if (receipt.getStatus() == ReceiptStatus.CONFIRMED) {
            operationId = items.stream()
                    .map(i -> transactions.findByTenantIdAndReceiptItemId(receipt.getTenantId(), i.getReceiptItemId()))
                    .filter(java.util.Optional::isPresent).map(o -> o.get().getOperationId()).findFirst().orElse(null);
        }
        return ReturnReceiptView.of(receipt, items, operationId);
    }

    private record ConfirmHash(UUID receiptId) {
    }
}
