package com.ragpos.inventory_service.application.service;

import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.adapter.out.persistence.entity.InventoryBalanceEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockAdjustmentRequestEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockCountEntity;
import com.ragpos.inventory_service.adapter.out.persistence.repository.InventoryBalanceRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockAdjustmentRequestRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockCountRepository;
import com.ragpos.inventory_service.application.port.in.StockCountUseCase;
import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.StockCountView;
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
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class StockCountService implements StockCountUseCase {

    private static final int MAX_PAGE_SIZE = 200;

    private final InventoryBalanceRepository balances;
    private final StockCountRepository counts;
    private final StockAdjustmentRequestRepository adjustments;

    public StockCountService(InventoryBalanceRepository balances, StockCountRepository counts,
                             StockAdjustmentRequestRepository adjustments) {
        this.balances = balances;
        this.counts = counts;
        this.adjustments = adjustments;
    }

    @Override
    @Transactional
    public StockCountView count(UUID tenantId, UUID actorUserId, UUID productId, BigDecimal countedQuantity, String note) {
        if (countedQuantity == null || countedQuantity.signum() < 0) {
            throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng thực đếm không được âm.");
        }
        InventoryBalanceEntity balance = balances.findByTenantIdAndProductId(tenantId, productId)
                .orElseThrow(() -> DomainException.notFound("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho."));
        StockCountEntity count = newCount(balance, actorUserId, scaled(countedQuantity, balance),
                note == null || note.isBlank() ? null : note.trim());
        return StockCountView.of(counts.saveAndFlush(count), null);
    }

    /** Snapshot of the balance at this moment: S, its version (cutoff) and the counted quantity. Not yet persisted. */
    static StockCountEntity newCount(InventoryBalanceEntity balance, UUID actorUserId, BigDecimal actualQuantity, String note) {
        StockCountEntity count = new StockCountEntity();
        count.setTenantId(balance.getTenantId());
        count.setProductId(balance.getProductId());
        count.setCountSessionId(UUID.randomUUID());
        count.setCountedAt(Instant.now());
        count.setCutoffVersion(balance.getVersion());
        count.setSystemQuantity(balance.getOnHandQuantity());
        count.setActualQuantity(actualQuantity);
        count.setCountedBy(actorUserId);
        count.setNote(note);
        return count;
    }

    static BigDecimal scaled(BigDecimal quantity, InventoryBalanceEntity balance) {
        BigDecimal scaled = MoneyMath.quantity(quantity, balance.getQuantityScale());
        if (scaled.compareTo(quantity) != 0) {
            throw DomainException.badRequest("INVALID_QUANTITY",
                    "Số lượng vượt quá độ chính xác của đơn vị tính (" + balance.getQuantityScale() + " chữ số thập phân).");
        }
        return scaled;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<StockCountView> list(UUID tenantId, UUID productId, int page, int size) {
        Specification<StockCountEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (productId != null) predicates.add(cb.equal(root.get("productId"), productId));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        int safeSize = size <= 0 ? 20 : Math.min(size, MAX_PAGE_SIZE);
        Page<StockCountEntity> result = counts.findAll(spec, PageRequest.of(Math.max(page, 0), safeSize, Sort.by("countedAt").descending()));
        List<UUID> ids = result.getContent().stream().map(StockCountEntity::getCountId).toList();
        Map<UUID, UUID> adjustmentByCount = ids.isEmpty() ? Map.of() : adjustments.findByTenantIdAndCountIdIn(tenantId, ids).stream()
                .collect(Collectors.toMap(StockAdjustmentRequestEntity::getCountId, StockAdjustmentRequestEntity::getAdjustmentId));
        return PageResult.from(result, c -> StockCountView.of(c, adjustmentByCount.get(c.getCountId())));
    }
}
