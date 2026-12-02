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
