package com.ragpos.inventory_service.application.service;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.adapter.out.persistence.entity.InventoryBalanceEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockTransactionEntity;
import com.ragpos.inventory_service.adapter.out.persistence.repository.InventoryBalanceRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockTransactionRepository;
import com.ragpos.inventory_service.application.command.StockMovementCommand;
import com.ragpos.inventory_service.application.port.in.StockMovementUseCase;
import com.ragpos.inventory_service.application.query.StockMovementResult;
import com.ragpos.inventory_service.domain.model.MovementType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Service
public class StockMovementService implements StockMovementUseCase {

    private static final String SOURCE_SERVICE = "inventory-service";
    private static final String DEFAULT_STOCK_IN_REASON = "Nhập kho thủ công";

    private final InventoryBalanceRepository balances;
    private final StockTransactionRepository transactions;
    private final IdempotencyService idempotency;

    public StockMovementService(InventoryBalanceRepository balances, StockTransactionRepository transactions,
                                IdempotencyService idempotency) {
        this.balances = balances;
        this.transactions = transactions;
        this.idempotency = idempotency;
    }

    @Override
    @Transactional
    public StockMovementResult stockIn(UUID tenantId, UUID actorUserId, String idempotencyKey, StockMovementCommand command) {
        return move(MovementType.STOCK_IN, tenantId, actorUserId, idempotencyKey, command);
    }

    @Override
    @Transactional
    public StockMovementResult stockOut(UUID tenantId, UUID actorUserId, String idempotencyKey, StockMovementCommand command) {
        return move(MovementType.STOCK_OUT, tenantId, actorUserId, idempotencyKey, command);
    }

    private StockMovementResult move(MovementType type, UUID tenantId, UUID actorUserId, String idempotencyKey,
                                     StockMovementCommand command) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128) {
            throw DomainException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Thiếu hoặc sai header Idempotency-Key.");
        }
        if (command.quantity() == null || command.quantity().signum() <= 0) {
            throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng phải lớn hơn 0.");
        }
        String trimmed = command.reason() == null ? "" : command.reason().trim();
        if (type == MovementType.STOCK_OUT && trimmed.isEmpty()) {
            throw DomainException.badRequest("REASON_REQUIRED", "Xuất kho phải có lý do.");
        }
        String reason = trimmed.isEmpty() ? DEFAULT_STOCK_IN_REASON : trimmed;
        // Record components serialise in declaration order, so the hash is stable across retries.
        HashPayload payload = new HashPayload(type, command.productId(),
                command.quantity().stripTrailingZeros().toPlainString(), reason);
        IdempotentRequest request = new IdempotentRequest(tenantId, type.name(), idempotencyKey.trim(),
                idempotency.hash(actorUserId, payload), actorUserId, SOURCE_SERVICE);

        return idempotency.execute(request, StockMovementResult.class, operationId -> {
            InventoryBalanceEntity balance = balances.lockByTenantIdAndProductId(tenantId, command.productId())
                    .orElseThrow(() -> DomainException.notFound("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho."));
            BigDecimal quantity = MoneyMath.quantity(command.quantity(), balance.getQuantityScale());
            if (quantity.compareTo(command.quantity()) != 0) {
                throw DomainException.badRequest("INVALID_QUANTITY",
                        "Số lượng vượt quá độ chính xác của đơn vị tính (" + balance.getQuantityScale() + " chữ số thập phân).");
            }
            BigDecimal onHandBefore = balance.getOnHandQuantity();
            BigDecimal reserved = balance.getReservedQuantity();
            BigDecimal delta = type == MovementType.STOCK_OUT ? quantity.negate() : quantity;
            if (type == MovementType.STOCK_OUT) {
                BigDecimal available = onHandBefore.subtract(reserved);
                if (quantity.compareTo(available) > 0) {
                    throw DomainException.conflict("INSUFFICIENT_STOCK",
                            "Chỉ còn " + available.stripTrailingZeros().toPlainString() + " " + balance.getUnitCode()
                                    + " khả dụng (đã trừ lượng đang giữ); không thể xuất "
                                    + quantity.stripTrailingZeros().toPlainString() + ".");
                }
            }
            BigDecimal onHandAfter = onHandBefore.add(delta);
            balance.setOnHandQuantity(onHandAfter);
            balance.setVersion(balance.getVersion() + 1);
            balances.saveAndFlush(balance);

            StockTransactionEntity ledger = new StockTransactionEntity();
            ledger.setTenantId(tenantId);
            ledger.setProductId(command.productId());
            ledger.setMovementType(type);
            ledger.setQuantityDelta(delta);
            ledger.setOnHandBefore(onHandBefore);
            ledger.setOnHandAfter(onHandAfter);
            ledger.setReservedBefore(reserved);
            ledger.setReservedAfter(reserved);
            ledger.setOperationId(operationId);
            ledger.setActorUserId(actorUserId);
            ledger.setSourceService(SOURCE_SERVICE);
            ledger.setReason(reason);
            ledger.setOccurredAt(Instant.now());
            StockTransactionEntity saved = transactions.saveAndFlush(ledger);
            return new StockMovementResult(BalanceMapper.toView(saved), BalanceMapper.toView(balance));
        });
    }

    private record HashPayload(MovementType type, UUID productId, String quantity, String reason) {
    }
}
