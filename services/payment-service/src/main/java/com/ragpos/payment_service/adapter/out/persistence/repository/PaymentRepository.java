package com.ragpos.payment_service.adapter.out.persistence.repository;

import com.ragpos.payment_service.adapter.out.persistence.entity.PaymentEntity;
import com.ragpos.payment_service.domain.model.PaymentStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<PaymentEntity, UUID> {

    Optional<PaymentEntity> findByTenantIdAndPaymentId(UUID tenantId, UUID paymentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PaymentEntity p where p.tenantId = :tenantId and p.paymentId = :paymentId")
    Optional<PaymentEntity> lockByTenantIdAndPaymentId(@Param("tenantId") UUID tenantId, @Param("paymentId") UUID paymentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PaymentEntity p where p.providerName = :provider and p.providerTransactionId = :transactionId")
    Optional<PaymentEntity> lockByProviderTransaction(@Param("provider") String provider, @Param("transactionId") String transactionId);

    List<PaymentEntity> findByTenantIdAndOrderIdOrderByCreatedAtDesc(UUID tenantId, UUID orderId);

    boolean existsByTenantIdAndOrderIdAndPaidAtIsNotNull(UUID tenantId, UUID orderId);

    List<PaymentEntity> findByStatusAndExpiresAtBefore(PaymentStatus status, Instant cutoff);
}
