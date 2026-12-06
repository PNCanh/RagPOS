package com.ragpos.payment_service.application.service;

import com.ragpos.payment_service.adapter.out.persistence.entity.PaymentEntity;
import com.ragpos.payment_service.adapter.out.persistence.entity.RefundEntity;
import com.ragpos.payment_service.application.port.out.SalesPort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Tells Sales about a settled payment once the row is committed, so Sales never sees a result it cannot read back. */
@Component
public class SalesNotifier {

    private final SalesPort sales;

    public SalesNotifier(SalesPort sales) {
        this.sales = sales;
    }

    public void afterCommit(PaymentEntity payment) {
        afterCommit(() -> sales.notifyResult(payment.getTenantId(), payment.getOrderId(), payment.getPaymentId(),
                payment.getStatus().name()));
    }

    /** Same for a refund that belongs to a Sales return request. */
    public void afterRefundCommit(RefundEntity refund) {
        if (refund.getReturnId() == null) {
            return;
        }
        afterCommit(() -> sales.notifyRefundResult(refund.getTenantId(), refund.getReturnId(), refund.getRefundId(),
                refund.getStatus().name()));
    }

    private static void afterCommit(Runnable call) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    call.run();
                }
            });
        } else {
            call.run();
        }
    }
}
