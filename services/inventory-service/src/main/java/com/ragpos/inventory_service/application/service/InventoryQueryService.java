package com.ragpos.inventory_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.adapter.out.persistence.entity.InventoryBalanceEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.ReservationHistoryEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockTransactionEntity;
import com.ragpos.inventory_service.adapter.out.persistence.repository.InventoryBalanceRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.ReservationHistoryRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockTransactionRepository;
import com.ragpos.inventory_service.application.port.in.InventoryQueryUseCase;
import com.ragpos.inventory_service.application.query.BalanceSummary;
import com.ragpos.inventory_service.application.query.BalanceView;
import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.ReservationHistoryView;
import com.ragpos.inventory_service.application.query.StockTransactionView;
import com.ragpos.inventory_service.domain.model.MovementType;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class InventoryQueryService implements InventoryQueryUseCase {

    private static final int MAX_PAGE_SIZE = 200;

    private final InventoryBalanceRepository balances;
    private final StockTransactionRepository transactions;
    private final ReservationHistoryRepository reservationHistory;

    public InventoryQueryService(InventoryBalanceRepository balances, StockTransactionRepository transactions,
                                 ReservationHistoryRepository reservationHistory) {
        this.balances = balances;
        this.transactions = transactions;
        this.reservationHistory = reservationHistory;
    }

    @Override
    public PageResult<BalanceView> listBalances(UUID tenantId, List<UUID> productIds, boolean lowStockOnly, int page, int size) {
        Specification<InventoryBalanceEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (productIds != null && !productIds.isEmpty()) {
                predicates.add(root.get("productId").in(productIds));
            }
            if (lowStockOnly) {
                predicates.add(cb.isNotNull(root.get("minimumQuantity")));
                predicates.add(cb.greaterThan(root.get("minimumQuantity"), java.math.BigDecimal.ZERO));
                predicates.add(cb.lessThan(
                        cb.diff(root.<java.math.BigDecimal>get("onHandQuantity"), root.<java.math.BigDecimal>get("reservedQuantity")),
                        root.<java.math.BigDecimal>get("minimumQuantity")));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        var result = balances.findAll(spec, pageable(page, size, Sort.by("updatedAt").descending()));
        return PageResult.from(result, BalanceMapper::toView);
    }

    @Override
    public BalanceView getBalance(UUID tenantId, UUID productId) {
        return balances.findByTenantIdAndProductId(tenantId, productId)
                .map(BalanceMapper::toView)
                .orElseThrow(() -> DomainException.notFound("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho."));
    }

    @Override
    public BalanceSummary summarize(UUID tenantId) {
        return new BalanceSummary(
                balances.countByTenantId(tenantId),
                balances.sumReservedByTenant(tenantId),
                balances.countLowStockByTenant(tenantId)
        );
    }

    @Override
    public PageResult<StockTransactionView> listTransactions(UUID tenantId, UUID productId, MovementType type, UUID actorUserId,
                                                             Instant from, Instant to, int page, int size) {
        validateRange(from, to);
        Specification<StockTransactionEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (productId != null) predicates.add(cb.equal(root.get("productId"), productId));
            if (type != null) predicates.add(cb.equal(root.get("movementType"), type));
            if (actorUserId != null) predicates.add(cb.equal(root.get("actorUserId"), actorUserId));
            if (from != null) predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), from));
            if (to != null) predicates.add(cb.lessThan(root.get("occurredAt"), to));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        var result = transactions.findAll(spec, pageable(page, size, Sort.by("occurredAt").descending()));
        return PageResult.from(result, BalanceMapper::toView);
    }

    @Override
    public PageResult<ReservationHistoryView> listReservationHistory(UUID tenantId, UUID productId, Instant from, Instant to,
                                                                     int page, int size) {
        validateRange(from, to);
        Specification<ReservationHistoryEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (productId != null) predicates.add(cb.equal(root.get("productId"), productId));
            if (from != null) predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), from));
            if (to != null) predicates.add(cb.lessThan(root.get("occurredAt"), to));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        var result = reservationHistory.findAll(spec, pageable(page, size, Sort.by("occurredAt").descending()));
        return PageResult.from(result, BalanceMapper::toView);
    }

    private static void validateRange(Instant from, Instant to) {
        if (from != null && to != null && !to.isAfter(from)) {
            throw DomainException.badRequest("INVALID_RANGE", "Thời điểm kết thúc phải sau thời điểm bắt đầu.");
        }
    }

    private static PageRequest pageable(int page, int size, Sort sort) {
        int safeSize = size <= 0 ? 20 : Math.min(size, MAX_PAGE_SIZE);
        return PageRequest.of(Math.max(page, 0), safeSize, sort);
    }
}
