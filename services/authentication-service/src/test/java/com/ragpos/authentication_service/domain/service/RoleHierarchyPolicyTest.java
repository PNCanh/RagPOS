package com.ragpos.authentication_service.domain.service;

import com.ragpos.authentication_service.domain.model.RoleCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RoleHierarchyPolicyTest {

    @Test
    void ownerCanManageSubordinateTenantRolesOnly() {
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.OWNER, RoleCode.MANAGER)).isTrue();
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.OWNER, RoleCode.SALES_STAFF)).isTrue();
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.OWNER, RoleCode.WAREHOUSE_STAFF)).isTrue();
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.OWNER, RoleCode.OWNER)).isFalse();
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.OWNER, RoleCode.SYSTEM_ADMIN)).isFalse();
    }

    @Test
    void managerCanManageSalesAndWarehouseStaffOnly() {
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.MANAGER, RoleCode.SALES_STAFF)).isTrue();
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.MANAGER, RoleCode.WAREHOUSE_STAFF)).isTrue();
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.MANAGER, RoleCode.MANAGER)).isFalse();
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.MANAGER, RoleCode.OWNER)).isFalse();
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.MANAGER, RoleCode.SYSTEM_ADMIN)).isFalse();
    }

    @Test
    void nonManagementRolesCannotManageAnyone() {
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.SALES_STAFF, RoleCode.WAREHOUSE_STAFF)).isFalse();
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.WAREHOUSE_STAFF, RoleCode.SALES_STAFF)).isFalse();
        assertThat(RoleHierarchyPolicy.canManageTargetRole(RoleCode.SYSTEM_ADMIN, RoleCode.OWNER)).isFalse();
    }
}
