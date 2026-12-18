package com.ragpos.payment_service.application.command;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Closes QR sessions whose window passed without a provider result and tells Sales. */
@Component
@EnableScheduling
@ConditionalOnProperty(prefix = "ragpos.payment.qr-expiry", name = "enabled", havingValue = "true", matchIfMissing = true)
public class QrExpiryScheduler {

    private static final Logger log = LoggerFactory.getLogger(QrExpiryScheduler.class);

    private final QrPayments payments;

    public QrExpiryScheduler(QrPayments payments) {
        this.payments = payments;
    }

    @Scheduled(fixedDelayString = "${ragpos.payment.qr-expiry.interval-ms:30000}")
    public void run() {
        try {
            int expired = payments.expireOverdue();
            if (expired > 0) {
                log.info("Expired {} overdue QR payment(s)", expired);
            }
        } catch (RuntimeException ex) {
            log.warn("QR expiry run failed: {}", ex.toString());
        }
    }
}
