package com.ragpos.inventory_service.adapter.out.persistence.repository;

import com.ragpos.inventory_service.adapter.out.persistence.entity.StockTransactionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.UUID;

public interface StockTransactionRepository
        extends JpaRepository<StockTransactionEntity, UUID>, JpaSpecificationExecutor<StockTransactionEntity> {
}
