package com.ragpos.authentication_service.adapter.out.persistence.repository;

import com.ragpos.authentication_service.adapter.out.persistence.entity.UserEntity;
import com.ragpos.authentication_service.domain.model.RoleCode;
import com.ragpos.authentication_service.domain.model.UserStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {

    Optional<UserEntity> findByEmailNormalized(String emailNormalized);

    Optional<UserEntity> findByPhoneNormalized(String phoneNormalized);

    boolean existsByEmailNormalized(String emailNormalized);

    boolean existsByPhoneNormalized(String phoneNormalized);

    boolean existsByEmailNormalizedAndUserIdNot(String emailNormalized, UUID userId);

    boolean existsByPhoneNormalizedAndUserIdNot(String phoneNormalized, UUID userId);

    boolean existsByTenantIdAndRoleCodeAndStatus(UUID tenantId, RoleCode roleCode, UserStatus status);

    boolean existsByRoleCode(RoleCode roleCode);

    Optional<UserEntity> findFirstByRoleCodeOrderByCreatedAtAsc(RoleCode roleCode);

    Optional<UserEntity> findByUserIdAndTenantId(UUID userId, UUID tenantId);

    List<UserEntity> findByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    List<UserEntity> findByTenantIdAndStatusAndRoleCodeIn(UUID tenantId, UserStatus status, List<RoleCode> roleCodes);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE UserEntity u
               SET u.passwordFailCount = u.passwordFailCount + 1
             WHERE u.userId = :userId
            """)
    int incrementPasswordFailCount(@Param("userId") UUID userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE UserEntity u
               SET u.pinFailCount = u.pinFailCount + 1
             WHERE u.userId = :userId
            """)
    int incrementPinFailCount(@Param("userId") UUID userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE UserEntity u
               SET u.status = com.ragpos.authentication_service.domain.model.UserStatus.LOCKED,
                   u.authVersion = u.authVersion + 1
             WHERE u.userId = :userId
               AND u.status <> com.ragpos.authentication_service.domain.model.UserStatus.LOCKED
            """)
    int lockAccountOnMaxFailures(@Param("userId") UUID userId);
}
