package com.ragpos.authentication_service.adapter.out.persistence.repository;

import com.ragpos.authentication_service.adapter.out.persistence.entity.TenantEntity;
import com.ragpos.authentication_service.domain.model.TenantStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TenantRepository extends JpaRepository<TenantEntity, UUID> {

    boolean existsByTaxCode(String taxCode);

    Optional<TenantEntity> findByTaxCode(String taxCode);

    List<TenantEntity> findByStatusOrderByCreatedAtDesc(TenantStatus status);

    List<TenantEntity> findAllByOrderByCreatedAtDesc();
}
