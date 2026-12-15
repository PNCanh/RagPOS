/** Shapes returned by authentication-service (`/api/auth/*`). */
export type RoleCode = "SYSTEM_ADMIN" | "OWNER" | "MANAGER" | "SALES_STAFF" | "WAREHOUSE_STAFF";

export type TenantStatus = "PENDING" | "ACTIVE" | "LOCKED" | "EXPIRED";

export type TenantProfile = {
  tenantId: string;
  businessName: string;
  taxCode: string;
  phone: string;
  address: string;
  timeZone: string;
  currency: string;
  status: TenantStatus;
};

export type UserProfile = {
  userId: string;
  tenantId: string | null;
  businessName: string | null;
  fullName: string;
  email: string | null;
  phone: string | null;
  role: RoleCode;
  permissions: string[];
  mustChangePassword: boolean;
  mustSetupPin: boolean;
  tenant: TenantProfile | null;
};

export type AuthSessionResponse = {
  user: UserProfile;
  accessTokenExpiresAt: string;
};

export type RegisterResponse = {
  tenantId: string;
  ownerUserId: string;
  businessName: string;
  taxCode: string;
  status: TenantStatus;
  message: string;
};

export type PosStaff = {
  userId: string;
  fullName: string;
  role: RoleCode;
  pinConfigured: boolean;
  pinLocked: boolean;
  mustSetupPin: boolean;
};

export type MessageResponse = { message: string };

export const ROLE_LABELS: Record<RoleCode, string> = {
  SYSTEM_ADMIN: "Admin hệ thống",
  OWNER: "Chủ hộ",
  MANAGER: "Quản lý",
  SALES_STAFF: "Thu ngân",
  WAREHOUSE_STAFF: "Nhân viên kho",
};

/** Landing page after login per role. */
export function homeFor(role: RoleCode): string {
  switch (role) {
    case "SYSTEM_ADMIN":
      return "/admin";
    case "SALES_STAFF":
      return "/sales";
    case "WAREHOUSE_STAFF":
      return "/inventory";
    default:
      return "/overview";
  }
}

/** Shapes for staff administration, tenant administration, policies and audit (`feat/auth-staff-admin`). */
export type UserStatus = "ACTIVE" | "LOCKED" | "DISABLED";

export type PermissionEffect = "ALLOW" | "DENY";

export type StaffView = {
  userId: string;
  fullName: string;
  email: string | null;
  phone: string | null;
  role: RoleCode;
  status: UserStatus;
  mustChangePassword: boolean;
  mustSetupPin: boolean;
  pinConfigured: boolean;
  lastLoginAt: string | null;
  createdAt: string;
};

export type PermissionOverride = { permissionCode: string; effect: PermissionEffect };

export type StaffDetail = {
  staff: StaffView;
  rolePermissions: string[];
  overrides: PermissionOverride[];
  effectivePermissions: string[];
};

export type PermissionCatalogEntry = {
  permissionCode: string;
  serviceName: string;
  description: string;
};

export type StaffSupportResponse = {
  userId: string;
  fullName: string;
  roleCode: RoleCode;
  status: UserStatus;
  mustChangePassword: boolean;
  mustSetupPin: boolean;
  pinLocked: boolean;
  message: string;
};

export type TenantAdminView = {
  tenantId: string;
  businessName: string;
  taxCode: string;
  phone: string;
  address: string;
  status: TenantStatus;
  serviceExpiresAt: string | null;
  createdAt: string;
  ownerName: string | null;
  ownerEmail: string | null;
  ownerPhone: string | null;
};

export type PolicyView = {
  key: string;
  value: number | boolean;
  defaultValue: number | boolean;
  updatedAt: string | null;
};

export type AuditEntry = {
  auditId: string;
  tenantId: string | null;
  actorUserId: string | null;
  actorName: string | null;
  targetUserId: string | null;
  targetName: string | null;
  action: string;
  sourceService: string | null;
  result: "SUCCEEDED" | "FAILED";
  details: Record<string, unknown> | null;
  occurredAt: string;
};

export type AuditPage = {
  items: AuditEntry[];
  page: number;
  size: number;
  totalElements: number;
  systemScope: boolean;
};

/** Staff roles a caller may create or administer (mirrors RoleHierarchy on the backend). */
export function manageableRoles(callerRole: RoleCode): RoleCode[] {
  if (callerRole === "OWNER") return ["MANAGER", "SALES_STAFF", "WAREHOUSE_STAFF"];
  if (callerRole === "MANAGER") return ["SALES_STAFF", "WAREHOUSE_STAFF"];
  return [];
}
