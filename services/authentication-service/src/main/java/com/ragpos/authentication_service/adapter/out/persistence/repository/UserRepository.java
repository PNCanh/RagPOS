package com.ragpos.authentication_service.adapter.out.persistence.repository;

import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.UserStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {

    Optional<UserEntity> findByEmailNormalized(String emailNormalized);

    Optional<UserEntity> findByPhoneNormalized(String phoneNormalized);

    boolean existsByEmailNormalized(String emailNormalized);

    boolean existsByPhoneNormalized(String phoneNormalized);

    boolean existsByRoleCode(RoleCode roleCode);

    Optional<UserEntity> findFirstByRoleCodeOrderByCreatedAtAsc(RoleCode roleCode);

    Optional<UserEntity> findByUserIdAndTenantId(UUID userId, UUID tenantId);

    List<UserEntity> findByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    List<UserEntity> findByTenantIdAndStatusAndRoleCodeIn(UUID tenantId, UserStatus status, List<RoleCode> roleCodes);
}
