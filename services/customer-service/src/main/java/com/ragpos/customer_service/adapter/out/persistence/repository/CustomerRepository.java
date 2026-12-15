package com.ragpos.customer_service.adapter.out.persistence.repository;

import com.ragpos.customer_service.adapter.out.persistence.entity.CustomerEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Optional;
import java.util.UUID;

public interface CustomerRepository extends JpaRepository<CustomerEntity, UUID>, JpaSpecificationExecutor<CustomerEntity> {

    Optional<CustomerEntity> findByTenantIdAndCustomerId(UUID tenantId, UUID customerId);

    boolean existsByTenantIdAndPhone(UUID tenantId, String phone);
}
