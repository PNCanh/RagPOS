package com.ragpos.payment_service.adapter.out.persistence.repository;

import com.ragpos.payment_service.adapter.out.persistence.entity.PaymentNotificationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PaymentNotificationRepository extends JpaRepository<PaymentNotificationEntity, UUID> {

    Optional<PaymentNotificationEntity> findByProviderNameAndProviderEventId(String providerName, String providerEventId);
}
