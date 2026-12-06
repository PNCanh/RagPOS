package com.ragpos.inventory_service.application.service;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.adapter.out.persistence.entity.InventoryBalanceEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockAdjustmentRequestEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockCountEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockTransactionEntity;
import com.ragpos.inventory_service.adapter.out.persistence.repository.InventoryBalanceRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockAdjustmentRequestRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockCountRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockTransactionRepository;
import com.ragpos.inventory_service.application.port.in.StockAdjustmentUseCase;
import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.StockAdjustmentResult;
import com.ragpos.inventory_service.application.query.StockAdjustmentView;
import com.ragpos.inventory_service.domain.model.AdjustmentStatus;
import com.ragpos.inventory_service.domain.model.MovementType;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * FR-INV05. The request freezes a count's delta; approval locks the request and the balance, adds the delta to the
 * S current at that moment (SRS: count 100 → 95, a sale of 10 in between, approved S = 85, never 95), and books one
 * ADJUSTMENT row through operation_requests (request_key = adjustment:&lt;id&gt;). The approver must differ from the
 * requester (also a database CHECK).
 */
@Service
public class StockAdjustmentService implements StockAdjustmentUseCase {

    private static final String SOURCE_SERVICE = "inventory-service";
    private static final String OP_ADJUSTMENT = "ADJUSTMENT";
    private static final int MAX_PAGE_SIZE = 200;

    private final StockAdjustmentRequestRepository adjustments;
    private final StockCountRepository counts;
    private final InventoryBalanceRepository balances;
    private final StockTransactionRepository transactions;
    private final IdempotencyService idempotency;

    public StockAdjustmentService(StockAdjustmentRequestRepository adjustments, StockCountRepository counts,
                                  InventoryBalanceRepository balances, StockTransactionRepository transactions,
                                  IdempotencyService idempotency) {
        this.adjustments = adjustments;
        this.counts = counts;
        this.balances = balances;
        this.transactions = transactions;
        this.idempotency = idempotency;
    }

    @Override
    @Transactional
    public StockAdjustmentView request(UUID tenantId, UUID actorUserId, RequestCommand command) {
        String reason = command.reason() == null ? "" : command.reason().trim();
        if (reason.isEmpty()) {
            throw DomainException.badRequest("REASON_REQUIRED", "Yêu cầu điều chỉnh phải có lý do.");
        }
        StockCountEntity count = command.countId() != null
                ? countedDelta(tenantId, command)
                : implicitCount(tenantId, actorUserId, command);
        if (count.getDeltaQuantity().signum() == 0) {
            throw DomainException.badRequest("DELTA_ZERO", "Phiếu kiểm kê không lệch so với hệ thống, không cần điều chỉnh.");
        }

        // One PENDING request per product: a new one either waits or explicitly replaces (supersedes) the open one.
        Optional<StockAdjustmentRequestEntity> pending =
                adjustments.findByTenantIdAndProductIdAndStatus(tenantId, count.getProductId(), AdjustmentStatus.PENDING);
        if (command.supersedesId() != null) {
            StockAdjustmentRequestEntity old = pending.filter(p -> p.getAdjustmentId().equals(command.supersedesId()))
                    .orElseThrow(() -> DomainException.conflict("SUPERSEDES_NOT_PENDING",
                            "Yêu cầu được thay thế phải là yêu cầu đang chờ duyệt của cùng sản phẩm."));
            old.setStatus(AdjustmentStatus.REJECTED);
            old.setDecidedBy(actorUserId);
            old.setDecidedAt(Instant.now());
            old.setDecisionReason("Được thay bằng yêu cầu điều chỉnh mới.");
            adjustments.saveAndFlush(old);
        } else if (pending.isPresent()) {
            throw DomainException.conflict("ADJUSTMENT_PENDING_EXISTS",
                    "Sản phẩm đã có yêu cầu điều chỉnh đang chờ duyệt (" + pending.get().getAdjustmentId()
                            + "). Chờ duyệt xong hoặc gửi yêu cầu thay thế kèm supersedesId.");
        }

        StockAdjustmentRequestEntity request = new StockAdjustmentRequestEntity();
        request.setTenantId(tenantId);
        request.setProductId(count.getProductId());
        request.setCountId(count.getCountId());
        request.setReason(reason);
        request.setRequestedBy(actorUserId);
        request.setSupersedesId(command.supersedesId());
        return StockAdjustmentView.of(adjustments.saveAndFlush(request), count);
    }

    /** Delta comes from an existing count; a delta in the body must agree with it. */
    private StockCountEntity countedDelta(UUID tenantId, RequestCommand command) {
        StockCountEntity count = counts.findByTenantIdAndCountId(tenantId, command.countId())
                .orElseThrow(() -> DomainException.notFound("COUNT_NOT_FOUND", "Không tìm thấy phiếu kiểm kê."));
        if (command.productId() != null && !command.productId().equals(count.getProductId())) {
            throw DomainException.badRequest("PRODUCT_MISMATCH", "Phiếu kiểm kê không thuộc sản phẩm đã chọn.");
        }
        if (command.delta() != null && command.delta().compareTo(count.getDeltaQuantity()) != 0) {
            throw DomainException.badRequest("DELTA_MISMATCH",
                    "Chênh lệch gửi lên (" + plain(command.delta()) + ") khác chênh lệch của phiếu kiểm kê (" + plain(count.getDeltaQuantity()) + ").");
        }
        if (adjustments.existsByTenantIdAndCountId(tenantId, count.getCountId())) {
            throw DomainException.conflict("COUNT_ALREADY_REQUESTED", "Phiếu kiểm kê này đã có yêu cầu điều chỉnh. Kiểm kê lại để gửi yêu cầu mới.");
        }
        return count;
    }

    /** No count yet: record one against the current S so the delta stays immutable evidence. */
    private StockCountEntity implicitCount(UUID tenantId, UUID actorUserId, RequestCommand command) {
        if (command.productId() == null) {
            throw DomainException.badRequest("PRODUCT_REQUIRED", "Cần countId hoặc productId.");
        }
        if (command.delta() == null || command.delta().signum() == 0) {
            throw DomainException.badRequest("DELTA_ZERO", "Chênh lệch điều chỉnh phải khác 0.");
        }
        InventoryBalanceEntity balance = balances.lockByTenantIdAndProductId(tenantId, command.productId())
                .orElseThrow(() -> DomainException.notFound("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho."));
        BigDecimal actual = balance.getOnHandQuantity().add(StockCountService.scaled(command.delta(), balance));
        if (actual.signum() < 0) {
            throw DomainException.badRequest("INVALID_QUANTITY", "Tồn sau điều chỉnh không được âm.");
        }
        return counts.saveAndFlush(StockCountService.newCount(balance, actorUserId, actual, "Tạo từ yêu cầu điều chỉnh"));
    }

    @Override
    @Transactional
    public StockAdjustmentResult approve(UUID tenantId, UUID actorUserId, UUID adjustmentId, String note) {
        StockAdjustmentRequestEntity request = lock(tenantId, adjustmentId);
        StockCountEntity count = count(tenantId, request);
        if (request.getStatus() == AdjustmentStatus.APPROVED) {
            StockTransactionEntity applied = transactions.findByTenantIdAndAdjustmentId(tenantId, adjustmentId).orElse(null);
            InventoryBalanceEntity balance = balances.findByTenantIdAndProductId(tenantId, request.getProductId()).orElseThrow();
            return new StockAdjustmentResult(StockAdjustmentView.of(request, count),
                    applied == null ? null : BalanceMapper.toView(applied), BalanceMapper.toView(balance));
        }
        if (request.getStatus() == AdjustmentStatus.REJECTED) {
            throw DomainException.conflict("ADJUSTMENT_NOT_PENDING", "Yêu cầu điều chỉnh đã bị từ chối, không thể duyệt.");
        }
        if (request.getRequestedBy().equals(actorUserId)) {
            throw DomainException.conflict("SELF_APPROVAL_FORBIDDEN",
                    "Người duyệt phải khác người đã gửi yêu cầu điều chỉnh. Hãy nhờ Chủ hộ hoặc người có quyền khác duyệt.");
        }
        String decision = note == null || note.isBlank() ? null : note.trim();
        IdempotentRequest op = new IdempotentRequest(tenantId, OP_ADJUSTMENT, "adjustment:" + adjustmentId,
                idempotency.hash(actorUserId, new HashPayload(adjustmentId, "APPROVE")), actorUserId, SOURCE_SERVICE);
        return idempotency.execute(op, StockAdjustmentResult.class, operationId -> {
            InventoryBalanceEntity balance = balances.lockByTenantIdAndProductId(tenantId, request.getProductId())
                    .orElseThrow(() -> DomainException.notFound("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho."));
            BigDecimal delta = count.getDeltaQuantity();
            BigDecimal onHandBefore = balance.getOnHandQuantity();
            BigDecimal reserved = balance.getReservedQuantity();
            BigDecimal onHandAfter = onHandBefore.add(delta);
            if (onHandAfter.signum() < 0) {
                throw DomainException.conflict("ADJUSTMENT_BELOW_ZERO",
                        "Tồn hiện tại " + plain(onHandBefore) + " " + balance.getUnitCode() + " cộng chênh lệch " + plain(delta)
                                + " cho kết quả âm; kiểm kê lại trước khi điều chỉnh.");
            }
            if (onHandAfter.compareTo(reserved) < 0) {
                throw DomainException.conflict("ADJUSTMENT_BELOW_RESERVED",
                        "Tồn sau điều chỉnh (" + plain(onHandAfter) + ") thấp hơn lượng đang giữ cho đơn (" + plain(reserved)
                                + " " + balance.getUnitCode() + "); chờ các đơn hoàn tất hoặc kiểm kê lại.");
            }
            balance.setOnHandQuantity(onHandAfter);
            balance.setVersion(balance.getVersion() + 1);
            balances.saveAndFlush(balance);

            Instant now = Instant.now();
            request.setStatus(AdjustmentStatus.APPROVED);
            request.setDecidedBy(actorUserId);
            request.setDecidedAt(now);
            request.setDecisionReason(decision);
            adjustments.saveAndFlush(request);

            StockTransactionEntity ledger = new StockTransactionEntity();
            ledger.setTenantId(tenantId);
            ledger.setProductId(request.getProductId());
            ledger.setMovementType(MovementType.ADJUSTMENT);
            ledger.setQuantityDelta(delta);
            ledger.setOnHandBefore(onHandBefore);
            ledger.setOnHandAfter(onHandAfter);
            ledger.setReservedBefore(reserved);
            ledger.setReservedAfter(reserved);
            ledger.setAdjustmentId(adjustmentId);
            ledger.setOperationId(operationId);
            ledger.setActorUserId(actorUserId);
            ledger.setSourceService(SOURCE_SERVICE);
            ledger.setReason("Điều chỉnh sau kiểm kê: " + request.getReason());
            ledger.setOccurredAt(now);
            StockTransactionEntity saved = transactions.saveAndFlush(ledger);
            return new StockAdjustmentResult(StockAdjustmentView.of(request, count), BalanceMapper.toView(saved), BalanceMapper.toView(balance));
        });
    }

    @Override
    @Transactional
    public StockAdjustmentView reject(UUID tenantId, UUID actorUserId, UUID adjustmentId, String note) {
        StockAdjustmentRequestEntity request = lock(tenantId, adjustmentId);
        StockCountEntity count = count(tenantId, request);
        if (request.getStatus() == AdjustmentStatus.REJECTED) {
            return StockAdjustmentView.of(request, count);
        }
        if (request.getStatus() == AdjustmentStatus.APPROVED) {
            throw DomainException.conflict("ADJUSTMENT_NOT_PENDING", "Yêu cầu điều chỉnh đã được duyệt và áp dụng, không thể từ chối.");
        }
        if (note == null || note.isBlank()) {
            throw DomainException.badRequest("REASON_REQUIRED", "Từ chối điều chỉnh phải có lý do.");
        }
        request.setStatus(AdjustmentStatus.REJECTED);
        request.setDecidedBy(actorUserId);
        request.setDecidedAt(Instant.now());
        request.setDecisionReason(note.trim());
        return StockAdjustmentView.of(adjustments.saveAndFlush(request), count);
    }

    @Override
    @Transactional(readOnly = true)
    public StockAdjustmentView get(UUID tenantId, UUID adjustmentId) {
        StockAdjustmentRequestEntity request = adjustments.findByTenantIdAndAdjustmentId(tenantId, adjustmentId)
                .orElseThrow(() -> DomainException.notFound("ADJUSTMENT_NOT_FOUND", "Không tìm thấy yêu cầu điều chỉnh."));
        return StockAdjustmentView.of(request, count(tenantId, request));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<StockAdjustmentView> list(UUID tenantId, AdjustmentStatus status, UUID productId, int page, int size) {
        Specification<StockAdjustmentRequestEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (status != null) predicates.add(cb.equal(root.get("status"), status));
            if (productId != null) predicates.add(cb.equal(root.get("productId"), productId));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        int safeSize = size <= 0 ? 20 : Math.min(size, MAX_PAGE_SIZE);
        Page<StockAdjustmentRequestEntity> result = adjustments.findAll(spec,
                PageRequest.of(Math.max(page, 0), safeSize, Sort.by("createdAt").descending()));
        List<UUID> countIds = result.getContent().stream().map(StockAdjustmentRequestEntity::getCountId).toList();
        Map<UUID, StockCountEntity> byId = countIds.isEmpty() ? Map.of() : counts.findByTenantIdAndCountIdIn(tenantId, countIds).stream()
                .collect(Collectors.toMap(StockCountEntity::getCountId, Function.identity()));
        return PageResult.from(result, a -> StockAdjustmentView.of(a, byId.get(a.getCountId())));
    }

    private StockAdjustmentRequestEntity lock(UUID tenantId, UUID adjustmentId) {
        return adjustments.lockByTenantIdAndAdjustmentId(tenantId, adjustmentId)
                .orElseThrow(() -> DomainException.notFound("ADJUSTMENT_NOT_FOUND", "Không tìm thấy yêu cầu điều chỉnh."));
    }

    private StockCountEntity count(UUID tenantId, StockAdjustmentRequestEntity request) {
        return counts.findByTenantIdAndCountId(tenantId, request.getCountId())
                .orElseThrow(() -> DomainException.notFound("COUNT_NOT_FOUND", "Không tìm thấy phiếu kiểm kê của yêu cầu."));
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private record HashPayload(UUID adjustmentId, String action) {
    }
}
