package com.ragpos.inventory_service.application.service;

import com.ragpos.inventory_service.adapter.out.persistence.entity.StockReservationEntity;
import com.ragpos.inventory_service.adapter.out.persistence.repository.StockReservationRepository;
import com.ragpos.inventory_service.application.port.in.ReservationUseCase;
import com.ragpos.inventory_service.domain.model.ReservationStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** Every 30 s: expire overdue holds one by one, each in its own transaction, so one failure never blocks the rest. */
@Component
public class ReservationExpiryScheduler {

    private static final Logger log = LoggerFactory.getLogger(ReservationExpiryScheduler.class);

    private final StockReservationRepository reservations;
    private final ReservationUseCase useCase;

    public ReservationExpiryScheduler(StockReservationRepository reservations, ReservationUseCase useCase) {
        this.reservations = reservations;
        this.useCase = useCase;
    }

    @Scheduled(fixedDelayString = "${ragpos.reservation.expiry-check-ms:30000}", initialDelayString = "${ragpos.reservation.expiry-check-ms:30000}")
    public int expireOverdue() {
        int changed = 0;
        for (StockReservationEntity due : reservations
                .findTop50ByStatusAndRequiresReconciliationFalseAndExpiresAtBeforeOrderByExpiresAtAsc(ReservationStatus.ACTIVE, Instant.now())) {
            try {
                if (useCase.expireIfDue(due.getTenantId(), due.getReservationId())) {
                    changed++;
                }
            } catch (RuntimeException ex) {
                log.warn("Could not process overdue reservation {}: {}", due.getReservationId(), ex.getMessage());
            }
        }
        return changed;
    }
}
