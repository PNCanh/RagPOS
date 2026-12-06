package com.ragpos.payment_service.application.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Closes QR sessions whose window passed without a provider result (BR: no money, no order completion). */
@Component
public class PaymentExpiryScheduler {

    private final PaymentService paymentService;

    public PaymentExpiryScheduler(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @Scheduled(fixedDelayString = "${ragpos.payment.expiry-check-ms:30000}")
    public void run() {
        paymentService.expireOverdue();
    }
}
