package com.ragpos.authentication_service.adapter.out.persistence.repository;

import com.ragpos.authentication_service.adapter.out.persistence.entity.RolePermissionEntity;
import com.ragpos.authentication_service.adapter.out.persistence.entity.RolePermissionId;
import com.ragpos.authentication_service.domain.model.RoleCode;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RolePermissionRepository extends JpaRepository<RolePermissionEntity, RolePermissionId> {

    List<RolePermissionEntity> findByIdRoleCode(RoleCode roleCode);
}
