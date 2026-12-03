package com.ragpos.inventory_service.application.service;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.adapter.out.persistence.entity.InventoryBalanceEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.ReservationHistoryEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockReservationEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockReservationItemEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockTransactionEntity;
import com.ragpos.inventory_service.adapter.out.persistence.repository.InventoryBalanceRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.ReservationHistoryRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockReservationItemRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockReservationRepository;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockTransactionRepository;
import com.ragpos.inventory_service.application.command.ReserveCommand;
import com.ragpos.inventory_service.application.port.in.ReservationUseCase;
import com.ragpos.inventory_service.application.port.out.SalesPort;
import com.ragpos.inventory_service.application.port.out.SalesPort.OrderPaymentState;
import com.ragpos.inventory_service.application.query.CommitResult;
import com.ragpos.inventory_service.application.query.ReservationView;
import com.ragpos.inventory_service.domain.model.MovementType;
import com.ragpos.inventory_service.domain.model.ReservationAction;
import com.ragpos.inventory_service.domain.model.ReservationStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Stock holds for confirmed orders. R (reserved) moves on reserve/release/expire; S and R both move on commit, which
 * writes SALE_OUT ledger rows under one operation_requests id. Balances are always locked ascending by product id.
 */
@Service
public class ReservationService implements ReservationUseCase {

    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);
    private static final String SOURCE_SERVICE = "inventory-service";
    private static final String OP_RESERVE = "RESERVE";
    private static final String OP_SALE_OUT = "SALE_OUT";

    private final StockReservationRepository reservations;
    private final StockReservationItemRepository items;
    private final InventoryBalanceRepository balances;
    private final ReservationHistoryRepository history;
    private final StockTransactionRepository transactions;
    private final IdempotencyService idempotency;
    private final SalesPort sales;
    private final Duration holdDuration;

    public ReservationService(StockReservationRepository reservations, StockReservationItemRepository items,
                              InventoryBalanceRepository balances, ReservationHistoryRepository history,
                              StockTransactionRepository transactions, IdempotencyService idempotency, SalesPort sales,
                              @Value("${ragpos.reservation.hold-minutes:10}") long holdMinutes) {
        this.reservations = reservations;
        this.items = items;
        this.balances = balances;
        this.history = history;
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.sales = sales;
        this.holdDuration = Duration.ofMinutes(holdMinutes);
    }

    @Override
    @Transactional
    public ReservationView reserve(UUID tenantId, UUID actorUserId, String idempotencyKey, ReserveCommand command) {
        requireKey(idempotencyKey);
        if (command.orderId() == null) {
            throw DomainException.badRequest("ORDER_ID_REQUIRED", "Thiếu orderId.");
        }
        if (command.lines() == null || command.lines().isEmpty()) {
            throw DomainException.badRequest("LINES_REQUIRED", "Phải có ít nhất một dòng để giữ hàng.");
        }
        List<ReserveCommand.Line> lines = new ArrayList<>(command.lines());
        lines.sort(Comparator.comparing(ReserveCommand.Line::productId));
        Set<UUID> seen = new HashSet<>();
        for (ReserveCommand.Line line : lines) {
            if (line.productId() == null || line.orderItemId() == null) {
                throw DomainException.badRequest("LINE_INVALID", "Mỗi dòng cần productId và orderItemId.");
            }
            if (line.quantity() == null || line.quantity().signum() <= 0) {
                throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng giữ phải lớn hơn 0.");
            }
            if (!seen.add(line.productId())) {
                throw DomainException.badRequest("DUPLICATE_PRODUCT", "Một sản phẩm chỉ được xuất hiện một dòng trong đơn.");
            }
        }
        List<HashLine> hashLines = lines.stream()
                .map(l -> new HashLine(l.orderItemId(), l.productId(), l.quantity().stripTrailingZeros().toPlainString())).toList();
        IdempotentRequest request = new IdempotentRequest(tenantId, OP_RESERVE, idempotencyKey.trim(),
                idempotency.hash(actorUserId, new ReserveHash(command.orderId(), hashLines)), actorUserId, SOURCE_SERVICE);

        return idempotency.execute(request, ReservationView.class, operationId -> {
            Optional<StockReservationEntity> active = reservations.findByTenantIdAndOrderIdAndStatus(tenantId, command.orderId(), ReservationStatus.ACTIVE);
            if (active.isPresent()) {
                // Same order confirmed again under a different key (e.g. after reopen+confirm within the hold): reuse the hold.
                return view(active.get());
            }
            Map<UUID, InventoryBalanceEntity> locked = new LinkedHashMap<>();
            Map<String, String> shortages = new LinkedHashMap<>();
            for (ReserveCommand.Line line : lines) {
                InventoryBalanceEntity balance = balances.lockByTenantIdAndProductId(tenantId, line.productId())
                        .orElse(null);
                if (balance == null) {
                    shortages.put(line.productId().toString(), "Sản phẩm chưa có số dư tồn kho");
                    continue;
                }
                BigDecimal quantity = MoneyMath.quantity(line.quantity(), balance.getQuantityScale());
                if (quantity.compareTo(line.quantity()) != 0) {
                    throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng vượt quá độ chính xác của đơn vị tính ("
                            + balance.getQuantityScale() + " chữ số thập phân).");
                }
                BigDecimal available = balance.getOnHandQuantity().subtract(balance.getReservedQuantity());
                if (available.compareTo(quantity) < 0) {
                    shortages.put(line.productId().toString(), "Khả dụng " + available.stripTrailingZeros().toPlainString()
                            + " " + balance.getUnitCode() + ", cần " + quantity.stripTrailingZeros().toPlainString());
                }
                locked.put(line.productId(), balance);
            }
            if (!shortages.isEmpty()) {
                throw new DomainException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK", "Không đủ hàng khả dụng để giữ cho đơn.", shortages);
            }
            Instant now = Instant.now();
            StockReservationEntity reservation = new StockReservationEntity();
            reservation.setTenantId(tenantId);
            reservation.setOrderId(command.orderId());
            reservation.setStatus(ReservationStatus.ACTIVE);
            reservation.setExpiresAt(now.plus(holdDuration));
            reservation = reservations.saveAndFlush(reservation);
            List<StockReservationItemEntity> saved = new ArrayList<>();
            for (ReserveCommand.Line line : lines) {
                InventoryBalanceEntity balance = locked.get(line.productId());
                BigDecimal quantity = MoneyMath.quantity(line.quantity(), balance.getQuantityScale());
                saved.add(items.saveAndFlush(StockReservationItemEntity.of(reservation, line.orderItemId(), line.productId(), quantity)));
                moveReserved(balance, reservation, quantity, ReservationAction.RESERVE, actorUserId, "Giữ hàng cho đơn " + command.orderId(), now);
            }
            return ReservationView.of(reservation, saved);
        });
    }

    @Override
    @Transactional(readOnly = true)
    public ReservationView get(UUID tenantId, UUID reservationId) {
        return view(reservations.findByTenantIdAndReservationId(tenantId, reservationId)
                .orElseThrow(() -> DomainException.notFound("RESERVATION_NOT_FOUND", "Không tìm thấy phiếu giữ hàng.")));
    }

    @Override
    @Transactional
    public ReservationView release(UUID tenantId, UUID actorUserId, UUID reservationId, String reason) {
        StockReservationEntity reservation = lock(tenantId, reservationId);
        switch (reservation.getStatus()) {
            case RELEASED, EXPIRED -> {
                return view(reservation);
            }
            case COMMITTED -> throw DomainException.conflict("RESERVATION_COMMITTED", "Hàng đã được trừ kho; không thể giải phóng.");
            case ACTIVE -> {
                String why = reason == null || reason.isBlank() ? "Giải phóng theo yêu cầu của bán hàng" : reason.trim();
                free(reservation, ReservationStatus.RELEASED, ReservationAction.RELEASE, actorUserId, why);
                return view(reservation);
            }
        }
        throw new IllegalStateException("unreachable");
    }

    @Override
    @Transactional
    public CommitResult commit(UUID tenantId, UUID actorUserId, String idempotencyKey, UUID reservationId, UUID orderId) {
        requireKey(idempotencyKey);
        IdempotentRequest request = new IdempotentRequest(tenantId, OP_SALE_OUT, idempotencyKey.trim(),
                idempotency.hash(actorUserId, new CommitHash(reservationId, orderId)), actorUserId, SOURCE_SERVICE);
        return idempotency.execute(request, CommitResult.class, operationId -> {
            StockReservationEntity reservation = lock(tenantId, reservationId);
            if (orderId != null && !orderId.equals(reservation.getOrderId())) {
                throw DomainException.conflict("RESERVATION_ORDER_MISMATCH", "Phiếu giữ hàng không thuộc đơn này.");
            }
            if (reservation.getStatus() != ReservationStatus.ACTIVE) {
                throw DomainException.conflict("RESERVATION_NOT_ACTIVE",
                        "Phiếu giữ hàng đang ở trạng thái " + reservation.getStatus() + "; không thể trừ kho.");
            }
            Instant now = Instant.now();
            List<CommitResult.Line> lines = new ArrayList<>();
            for (StockReservationItemEntity item : items.findByTenantIdAndReservationIdOrderByProductIdAsc(tenantId, reservationId)) {
                InventoryBalanceEntity balance = balances.lockByTenantIdAndProductId(tenantId, item.getProductId())
                        .orElseThrow(() -> DomainException.notFound("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho."));
                BigDecimal quantity = item.getQuantity();
                BigDecimal onHandBefore = balance.getOnHandQuantity();
                BigDecimal reservedBefore = balance.getReservedQuantity();
                if (reservedBefore.compareTo(quantity) < 0 || onHandBefore.compareTo(quantity) < 0) {
                    throw DomainException.conflict("RESERVATION_INCONSISTENT",
                            "Số dư tồn kho không còn khớp với lượng đang giữ; cần đối soát thủ công.");
                }
                balance.setOnHandQuantity(onHandBefore.subtract(quantity));
                balance.setReservedQuantity(reservedBefore.subtract(quantity));
                balance.setVersion(balance.getVersion() + 1);
                balances.saveAndFlush(balance);

                StockTransactionEntity ledger = new StockTransactionEntity();
                ledger.setTenantId(tenantId);
                ledger.setProductId(item.getProductId());
                ledger.setMovementType(MovementType.SALE_OUT);
                ledger.setQuantityDelta(quantity.negate());
                ledger.setOnHandBefore(onHandBefore);
                ledger.setOnHandAfter(balance.getOnHandQuantity());
                ledger.setReservedBefore(reservedBefore);
                ledger.setReservedAfter(balance.getReservedQuantity());
                ledger.setOrderId(reservation.getOrderId());
                ledger.setOrderItemId(item.getOrderItemId());
                ledger.setReservationId(reservationId);
                ledger.setOperationId(operationId);
                ledger.setActorUserId(actorUserId);
                ledger.setSourceService(SOURCE_SERVICE);
                ledger.setReason("Bán hàng, đơn " + reservation.getOrderId());
                ledger.setOccurredAt(now);
                StockTransactionEntity savedLedger = transactions.saveAndFlush(ledger);

                history.saveAndFlush(historyRow(reservation, item.getProductId(), ReservationAction.COMMIT, quantity.negate(),
                        reservedBefore, balance.getReservedQuantity(), actorUserId, "Trừ kho khi hoàn tất đơn", now));
                lines.add(new CommitResult.Line(item.getOrderItemId(), item.getProductId(), savedLedger.getTransactionId()));
            }
            reservation.setStatus(ReservationStatus.COMMITTED);
            reservation.setCommittedAt(now);
            reservations.saveAndFlush(reservation);
            return new CommitResult(reservationId, reservation.getOrderId(), operationId, lines);
        });
    }

    /**
     * Overdue hold: ask Sales. No payment, failed or expired payment → EXPIRE (free R). Money collected → keep the hold
     * and flag it for reconciliation (never free paid stock). Payment still pending → leave it for the next tick.
     */
    @Override
    @Transactional
    public boolean expireIfDue(UUID tenantId, UUID reservationId) {
        StockReservationEntity reservation = lock(tenantId, reservationId);
        if (reservation.getStatus() != ReservationStatus.ACTIVE || reservation.getExpiresAt().isAfter(Instant.now())
                || reservation.isRequiresReconciliation()) {
            return false;
        }
        Optional<OrderPaymentState> state = sales.paymentState(tenantId, reservation.getOrderId());
        String paymentState = state.map(OrderPaymentState::paymentState).orElse("UNKNOWN_ORDER");
        switch (paymentState) {
            case "NONE", "FAILED", "EXPIRED" -> {
                free(reservation, ReservationStatus.EXPIRED, ReservationAction.EXPIRE, null,
                        "Hết hạn giữ hàng, thanh toán: " + paymentState);
                return true;
            }
            case "PENDING" -> {
                return false;
            }
            default -> {
                reservation.setRequiresReconciliation(true);
                reservations.saveAndFlush(reservation);
                log.warn("Reservation {} of order {} is overdue but payment state is {}; flagged for reconciliation",
                        reservationId, reservation.getOrderId(), paymentState);
                return true;
            }
        }
    }

    private void free(StockReservationEntity reservation, ReservationStatus to, ReservationAction action, UUID actorUserId, String reason) {
        Instant now = Instant.now();
        for (StockReservationItemEntity item : items.findByTenantIdAndReservationIdOrderByProductIdAsc(reservation.getTenantId(), reservation.getReservationId())) {
            InventoryBalanceEntity balance = balances.lockByTenantIdAndProductId(reservation.getTenantId(), item.getProductId())
                    .orElseThrow(() -> DomainException.notFound("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho."));
            moveReserved(balance, reservation, item.getQuantity().negate(), action, actorUserId, reason, now);
        }
        reservation.setStatus(to);
        reservation.setReleasedAt(now);
        reservation.setReleaseReason(reason);
        reservations.saveAndFlush(reservation);
    }

    private void moveReserved(InventoryBalanceEntity balance, StockReservationEntity reservation, BigDecimal delta,
                              ReservationAction action, UUID actorUserId, String reason, Instant now) {
        BigDecimal before = balance.getReservedQuantity();
        BigDecimal after = before.add(delta);
        if (after.signum() < 0) {
            after = BigDecimal.ZERO.setScale(3);
            delta = after.subtract(before);
        }
        balance.setReservedQuantity(after);
        balances.saveAndFlush(balance);
        history.saveAndFlush(historyRow(reservation, balance.getProductId(), action, delta, before, after, actorUserId, reason, now));
    }

    private static ReservationHistoryEntity historyRow(StockReservationEntity reservation, UUID productId, ReservationAction action,
                                                       BigDecimal delta, BigDecimal before, BigDecimal after, UUID actorUserId,
                                                       String reason, Instant now) {
        ReservationHistoryEntity row = new ReservationHistoryEntity();
        row.setTenantId(reservation.getTenantId());
        row.setReservationId(reservation.getReservationId());
        row.setProductId(productId);
        row.setAction(action);
        row.setQuantityDelta(delta);
        row.setReservedBefore(before);
        row.setReservedAfter(after);
        row.setActorUserId(actorUserId);
        row.setSourceService(SOURCE_SERVICE);
        row.setReason(reason);
        row.setOccurredAt(now);
        return row;
    }

    private StockReservationEntity lock(UUID tenantId, UUID reservationId) {
        return reservations.lockByTenantIdAndReservationId(tenantId, reservationId)
                .orElseThrow(() -> DomainException.notFound("RESERVATION_NOT_FOUND", "Không tìm thấy phiếu giữ hàng."));
    }

    private ReservationView view(StockReservationEntity reservation) {
        return ReservationView.of(reservation,
                items.findByTenantIdAndReservationIdOrderByProductIdAsc(reservation.getTenantId(), reservation.getReservationId()));
    }

    private static void requireKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128) {
            throw DomainException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Thiếu hoặc sai header Idempotency-Key.");
        }
    }

    private record HashLine(UUID orderItemId, UUID productId, String quantity) {
    }

    private record ReserveHash(UUID orderId, List<HashLine> lines) {
    }

    private record CommitHash(UUID reservationId, UUID orderId) {
    }
}
