package com.ragpos.authentication_service.domain.service;

import com.ragpos.authentication_service.domain.model.RoleCode;

/**
 * Tenant role hierarchy for staff administration (BR-FR03-03): Owner manages Manager and staff,
 * Manager manages staff only, nobody manages an Owner or a System Admin.
 */
public final class RoleHierarchy {

    private RoleHierarchy() {
    }

    public static boolean canManage(RoleCode callerRole, RoleCode targetRole) {
        if (callerRole == RoleCode.OWNER) {
            return targetRole == RoleCode.MANAGER
                    || targetRole == RoleCode.SALES_STAFF
                    || targetRole == RoleCode.WAREHOUSE_STAFF;
        }
        if (callerRole == RoleCode.MANAGER) {
            return targetRole == RoleCode.SALES_STAFF
                    || targetRole == RoleCode.WAREHOUSE_STAFF;
        }
        return false;
    }
}
