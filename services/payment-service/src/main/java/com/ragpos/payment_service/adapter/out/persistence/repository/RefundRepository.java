package com.ragpos.payment_service.adapter.out.persistence.repository;

import com.ragpos.payment_service.adapter.out.persistence.entity.RefundEntity;
import com.ragpos.payment_service.domain.model.RefundStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RefundRepository extends JpaRepository<RefundEntity, UUID> {

    Optional<RefundEntity> findByTenantIdAndRefundId(UUID tenantId, UUID refundId);

    Optional<RefundEntity> findByTenantIdAndReturnId(UUID tenantId, UUID returnId);

    List<RefundEntity> findByTenantIdAndPaymentIdOrderByCreatedAtAsc(UUID tenantId, UUID paymentId);

    Page<RefundEntity> findByStatusAndRefundedAtGreaterThanEqualOrderByRefundedAtAsc(RefundStatus status, Instant since, Pageable pageable);
}
