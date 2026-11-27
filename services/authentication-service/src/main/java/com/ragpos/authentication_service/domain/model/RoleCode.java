package com.ragpos.authentication_service.domain.model;

public enum RoleCode {
    SYSTEM_ADMIN(RoleScope.SYSTEM, "Quản trị hệ thống"),
    OWNER(RoleScope.TENANT, "Chủ hộ kinh doanh"),
    MANAGER(RoleScope.TENANT, "Quản lý"),
    SALES_STAFF(RoleScope.TENANT, "Nhân viên bán hàng"),
    WAREHOUSE_STAFF(RoleScope.TENANT, "Nhân viên kho");

    private final RoleScope scope;
    private final String defaultDisplayName;

    RoleCode(RoleScope scope, String defaultDisplayName) {
        this.scope = scope;
        this.defaultDisplayName = defaultDisplayName;
    }

    public RoleScope getScope() {
        return scope;
    }

    public String getDefaultDisplayName() {
        return defaultDisplayName;
    }

    public boolean isSystemScoped() {
        return scope == RoleScope.SYSTEM;
    }

    public boolean isPinEligible() {
        return this == MANAGER || this == SALES_STAFF || this == WAREHOUSE_STAFF;
    }
}
