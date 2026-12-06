package com.ragpos.payment_service.application.service;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.outbox.OutboxPublisher;
import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.adapter.in.web.dto.PaymentRequests.CreateRefund;
import com.ragpos.payment_service.adapter.in.web.dto.PaymentRequests.RefundItem;
import com.ragpos.payment_service.adapter.out.persistence.entity.PaymentEntity;
import com.ragpos.payment_service.adapter.out.persistence.entity.RefundEntity;
import com.ragpos.payment_service.adapter.out.persistence.entity.RefundItemEntity;
import com.ragpos.payment_service.adapter.out.persistence.repository.PaymentRepository;
import com.ragpos.payment_service.adapter.out.persistence.repository.RefundItemRepository;
import com.ragpos.payment_service.adapter.out.persistence.repository.RefundRepository;
import com.ragpos.payment_service.application.port.out.PaymentProviderPort;
import com.ragpos.payment_service.application.query.PageResult;
import com.ragpos.payment_service.application.query.RefundView;
import com.ragpos.payment_service.domain.model.PaymentStatus;
import com.ragpos.payment_service.domain.model.RefundStatus;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** FR-POS11 money side: one refund per approved return, never above what was collected; emits RefundSucceeded. */
@Service
public class RefundService {

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final RefundItemRepository refundItems;
    private final PaymentProviderPort provider;
    private final IdempotencyService idempotency;
    private final OutboxPublisher outbox;
    private final SalesNotifier salesNotifier;

    public RefundService(PaymentRepository payments, RefundRepository refunds, RefundItemRepository refundItems,
                         PaymentProviderPort provider, IdempotencyService idempotency, OutboxPublisher outbox, SalesNotifier salesNotifier) {
        this.payments = payments;
        this.refunds = refunds;
        this.refundItems = refundItems;
        this.provider = provider;
        this.idempotency = idempotency;
        this.outbox = outbox;
        this.salesNotifier = salesNotifier;
    }

    public record CreatedRefund(UUID refundId) {
    }

    @Transactional
    public RefundView create(UUID tenantId, UUID actorId, UUID paymentId, CreateRefund request, String idempotencyKey, String sourceService) {
        if (actorId == null) {
            throw DomainException.badRequest("ACTOR_REQUIRED", "Thiếu người yêu cầu hoàn tiền.");
        }
        if (request.amount() == null || request.amount().signum() <= 0) {
            throw DomainException.badRequest("INVALID_AMOUNT", "Số tiền hoàn phải lớn hơn 0.");
        }
        BigDecimal amount = MoneyMath.money(request.amount());
        String key = request.returnId() != null ? "return:" + request.returnId()
                : idempotencyKey == null || idempotencyKey.isBlank() ? UUID.randomUUID().toString() : idempotencyKey.trim();
        IdempotentRequest op = new IdempotentRequest(tenantId, "REFUND_CREATE", key,
                idempotency.hash(actorId, Map.of("paymentId", paymentId.toString(), "amount", amount.toPlainString())), actorId, sourceService);
        CreatedRefund created = idempotency.execute(op, CreatedRefund.class, operationId -> {
            PaymentEntity payment = payments.lockByTenantIdAndPaymentId(tenantId, paymentId)
                    .orElseThrow(() -> DomainException.notFound("PAYMENT_NOT_FOUND", "Không tìm thấy giao dịch thanh toán."));
            if (payment.getPaidAt() == null || !payment.getStatus().isCollected()) {
                throw DomainException.conflict("PAYMENT_NOT_COLLECTED", "Chỉ hoàn tiền cho giao dịch đã thu thành công.");
            }
            String currency = request.currency() == null || request.currency().isBlank() ? payment.getCurrency() : request.currency().trim().toUpperCase();
            if (!currency.equals(payment.getCurrency())) {
                throw DomainException.badRequest("CURRENCY_MISMATCH", "Tiền tệ hoàn phải trùng với giao dịch gốc.");
            }
            BigDecimal committed = payment.getRefundedAmount().add(payment.getRefundReservedAmount());
            if (committed.add(amount).compareTo(payment.getAmount()) > 0) {
                throw DomainException.conflict("REFUND_EXCEEDS_PAYMENT",
                        "Tổng hoàn vượt số tiền đã thu (còn lại " + payment.getAmount().subtract(committed).toPlainString() + ").");
            }
            List<RefundItem> items = request.items() == null ? List.of() : request.items();
            BigDecimal allocated = BigDecimal.ZERO;
            for (RefundItem item : items) {
                if (item.allocatedAmount() == null || item.allocatedAmount().signum() <= 0) {
                    throw DomainException.badRequest("INVALID_ALLOCATION", "Số tiền phân bổ cho dòng hàng phải lớn hơn 0.");
                }
                allocated = allocated.add(MoneyMath.money(item.allocatedAmount()));
            }
            if (allocated.compareTo(amount) > 0) {
                throw DomainException.badRequest("INVALID_ALLOCATION", "Tổng phân bổ theo dòng vượt số tiền hoàn.");
            }
            RefundEntity refund = new RefundEntity();
            refund.setRefundId(UUID.randomUUID());
            refund.setTenantId(tenantId);
            refund.setPaymentId(paymentId);
            refund.setOrderId(payment.getOrderId());
            refund.setReturnId(request.returnId());
            refund.setAmount(amount);
            refund.setCurrency(currency);
            refund.setReason(request.reason().trim());
            refund.setRequestedBy(actorId);
            refund.setAllocationStatus(items.isEmpty() ? "NONE" : allocated.compareTo(amount) == 0 ? "COMPLETE" : "PARTIAL");
            refund.setProviderName(payment.getProviderName() == null ? "CASH" : payment.getProviderName());
            refund.setStatus(RefundStatus.PENDING);

            PaymentProviderPort.RefundOutcome outcome = payment.getProviderName() == null
                    ? new PaymentProviderPort.RefundOutcome(true, null, null)
                    : provider.refund(refund.getRefundId(), amount, currency, payment.getProviderTransactionId());
            if (outcome.succeeded()) {
                refund.setStatus(RefundStatus.SUCCEEDED);
                refund.setRefundedAt(Instant.now());
                refund.setProviderRefundId(outcome.providerRefundId());
                payment.setRefundedAmount(payment.getRefundedAmount().add(amount));
                payment.setStatus(payment.getRefundedAmount().compareTo(payment.getAmount()) == 0 ? PaymentStatus.REFUNDED : PaymentStatus.SUCCEEDED);
            } else {
                refund.setStatus(RefundStatus.FAILED);
            }
            refunds.saveAndFlush(refund);
            List<RefundItemEntity> lines = new ArrayList<>();
            for (RefundItem item : items) {
                lines.add(RefundItemEntity.of(refund, item.orderItemId(), item.returnItemId(), item.productId(),
                        item.returnedQuantity() == null ? BigDecimal.ZERO : item.returnedQuantity(), MoneyMath.money(item.allocatedAmount())));
            }
            refundItems.saveAllAndFlush(lines);
            payments.saveAndFlush(payment);
            salesNotifier.afterRefundCommit(refund);
            if (refund.getStatus() == RefundStatus.SUCCEEDED) {
                outbox.publish(tenantId, "RefundSucceeded", 1, "Refund", refund.getRefundId(), eventPayload(refund, lines));
            } else {
                throw DomainException.conflict("REFUND_FAILED", "Nhà cung cấp từ chối hoàn tiền: " + outcome.failureReason());
            }
            return new CreatedRefund(refund.getRefundId());
        });
        return get(tenantId, created.refundId());
    }

    @Transactional(readOnly = true)
    public RefundView get(UUID tenantId, UUID refundId) {
        RefundEntity refund = refunds.findByTenantIdAndRefundId(tenantId, refundId)
                .orElseThrow(() -> DomainException.notFound("REFUND_NOT_FOUND", "Không tìm thấy giao dịch hoàn tiền."));
        return RefundView.of(refund, refundItems.findByTenantIdAndRefundIdOrderByCreatedAtAsc(tenantId, refundId));
    }

    @Transactional(readOnly = true)
    public List<RefundView> byPayment(UUID tenantId, UUID paymentId) {
        return refunds.findByTenantIdAndPaymentIdOrderByCreatedAtAsc(tenantId, paymentId).stream()
                .map(r -> RefundView.of(r, refundItems.findByTenantIdAndRefundIdOrderByCreatedAtAsc(tenantId, r.getRefundId()))).toList();
    }

    /** Report reconciliation feed: succeeded refunds across tenants since a cursor. */
    @Transactional(readOnly = true)
    public PageResult<RefundView> succeededSince(Instant since, int page, int size) {
        PageRequest pageable = PageRequest.of(Math.max(page, 0), size <= 0 ? 100 : Math.min(size, 500));
        return PageResult.from(refunds.findByStatusAndRefundedAtGreaterThanEqualOrderByRefundedAtAsc(RefundStatus.SUCCEEDED,
                        since == null ? Instant.EPOCH : since, pageable),
                r -> RefundView.of(r, refundItems.findByTenantIdAndRefundIdOrderByCreatedAtAsc(r.getTenantId(), r.getRefundId())));
    }

    private static Map<String, Object> eventPayload(RefundEntity refund, List<RefundItemEntity> lines) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", refund.getTenantId().toString());
        payload.put("refundId", refund.getRefundId().toString());
        payload.put("paymentId", refund.getPaymentId().toString());
        payload.put("orderId", refund.getOrderId().toString());
        payload.put("returnId", refund.getReturnId() == null ? null : refund.getReturnId().toString());
        payload.put("amount", refund.getAmount());
        payload.put("currency", refund.getCurrency());
        payload.put("refundedAt", refund.getRefundedAt().toString());
        payload.put("items", lines.stream().map(l -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("orderItemId", l.getOrderItemId().toString());
            m.put("productId", l.getProductId().toString());
            m.put("returnedQuantity", l.getReturnedQuantity());
            m.put("allocatedAmount", l.getAllocatedAmount());
            return m;
        }).toList());
        return payload;
    }
}
