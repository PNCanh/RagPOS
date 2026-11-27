package com.ragpos.authentication_service.adapter.out.persistence.repository;

import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.UserPermissionId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface UserPermissionRepository extends JpaRepository<UserPermissionEntity, UserPermissionId> {

    List<UserPermissionEntity> findByIdTenantIdAndIdUserId(UUID tenantId, UUID userId);

    void deleteByIdTenantIdAndIdUserId(UUID tenantId, UUID userId);
}
