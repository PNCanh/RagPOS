package com.ragpos.authentication_service.domain.service;

import com.ragpos.authentication_service.domain.model.RoleCode;

/**
 * Pure domain rules for tenant staff role hierarchy and assignable staff roles.
 */
public final class RoleHierarchyPolicy {

    private RoleHierarchyPolicy() {
    }

    public static boolean isManagedStaffRole(RoleCode roleCode) {
        return roleCode == RoleCode.MANAGER
                || roleCode == RoleCode.SALES_STAFF
                || roleCode == RoleCode.WAREHOUSE_STAFF;
    }

    public static boolean canManageTargetRole(RoleCode callerRole, RoleCode targetRole) {
        if (callerRole == null || targetRole == null) {
            return false;
        }
        if (callerRole == RoleCode.OWNER) {
            return isManagedStaffRole(targetRole);
        }
        if (callerRole == RoleCode.MANAGER) {
            return targetRole == RoleCode.SALES_STAFF || targetRole == RoleCode.WAREHOUSE_STAFF;
        }
        return false;
    }
}
