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
  tenant?: TenantProfile | null;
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

/** Shapes for staff administration, tenant administration, policies and audit. */
export type UserStatus = "ACTIVE" | "LOCKED" | "DISABLED";

export type PermissionEffect = "ALLOW" | "DENY";

export type StaffMember = {
  userId: string;
  tenantId: string;
  fullName: string;
  email: string | null;
  phone: string | null;
  roleCode: RoleCode;
  status: UserStatus;
  mustChangePassword: boolean;
  mustSetupPin: boolean;
  pinLocked: boolean;
  lastLoginAt: string | null;
  createdAt: string;
};

export type StaffView = StaffMember;

export type PermissionOverride = { permissionCode: string; effect: PermissionEffect };

export type StaffPermissionsResponse = {
  userId: string;
  tenantId: string;
  roleCode: RoleCode;
  rolePermissions: string[];
  overrides: PermissionOverride[];
  effectivePermissions: string[];
};

export type PermissionCatalogEntry = {
  permissionCode: string;
  serviceName: string;
  description: string;
};

export const PERMISSION_CATALOG: readonly PermissionCatalogEntry[] = [
  { permissionCode: "tenant.manage", serviceName: "auth", description: "Quản lý danh sách, phê duyệt, khóa và gia hạn hộ kinh doanh" },
  { permissionCode: "policy.manage", serviceName: "auth", description: "Cấu hình chính sách bảo mật cấp hệ thống" },
  { permissionCode: "audit.view.system", serviceName: "auth", description: "Tra cứu nhật ký bảo mật toàn hệ thống" },
  { permissionCode: "staff.read", serviceName: "auth", description: "Xem danh sách nhân sự trong hộ kinh doanh" },
  { permissionCode: "staff.create", serviceName: "auth", description: "Tạo tài khoản quản lý và nhân viên trong hộ kinh doanh" },
  { permissionCode: "staff.update", serviceName: "auth", description: "Chỉnh sửa thông tin và vai trò nhân sự trong hộ kinh doanh" },
  { permissionCode: "staff.lock", serviceName: "auth", description: "Khóa, mở khóa hoặc ngừng hoạt động tài khoản nhân viên" },
  { permissionCode: "staff.support", serviceName: "auth", description: "Hỗ trợ mở khóa và cấp lại mật khẩu hoặc mã PIN nhân viên" },
  { permissionCode: "staff.permission.manage", serviceName: "auth", description: "Cấp hoặc thu hồi quyền bổ sung cho nhân sự" },
  { permissionCode: "audit.view.tenant", serviceName: "auth", description: "Tra cứu nhật ký bảo mật trong phạm vi hộ kinh doanh" },
  { permissionCode: "sales.order.create", serviceName: "sales", description: "Tạo và cập nhật đơn hàng nháp tại quầy POS" },
  { permissionCode: "sales.order.read.own", serviceName: "sales", description: "Tra cứu đơn hàng do bản thân thực hiện" },
  { permissionCode: "sales.order.read.all", serviceName: "sales", description: "Tra cứu toàn bộ đơn hàng của hộ kinh doanh" },
  { permissionCode: "sales.order.cancel", serviceName: "sales", description: "Hủy đơn hàng chưa hoàn tất" },
  { permissionCode: "sales.return.create", serviceName: "sales", description: "Tiếp nhận yêu cầu trả hàng" },
  { permissionCode: "sales.return.approve", serviceName: "sales", description: "Phê duyệt yêu cầu trả hàng và hoàn tiền" },
  { permissionCode: "sales.discount.manage", serviceName: "sales", description: "Thiết lập chính sách giảm giá của hộ kinh doanh" },
  { permissionCode: "product.read", serviceName: "product", description: "Tra cứu sản phẩm" },
  { permissionCode: "product.manage", serviceName: "product", description: "Quản lý sản phẩm và danh mục" },
  { permissionCode: "product.export", serviceName: "product", description: "Xuất danh sách sản phẩm" },
  { permissionCode: "customer.manage", serviceName: "customer", description: "Quản lý khách hàng" },
  { permissionCode: "inventory.read", serviceName: "inventory", description: "Tra cứu tồn kho, lượng giữ và danh sách sắp hết hàng" },
  { permissionCode: "inventory.stock_in", serviceName: "inventory", description: "Thực hiện nhập kho thủ công" },
  { permissionCode: "inventory.stock_out", serviceName: "inventory", description: "Thực hiện xuất kho ngoài giao dịch bán hàng" },
  { permissionCode: "inventory.count", serviceName: "inventory", description: "Thực hiện kiểm kê và gửi yêu cầu điều chỉnh tồn kho" },
  { permissionCode: "inventory.history.read", serviceName: "inventory", description: "Tra cứu lịch sử biến động và giữ hàng trong kho" },
  { permissionCode: "inventory.return.receive", serviceName: "inventory", description: "Tiếp nhận hàng trả vào kho" },
  { permissionCode: "inventory.adjust.approve", serviceName: "inventory", description: "Phê duyệt hoặc từ chối yêu cầu điều chỉnh tồn kho" },
  { permissionCode: "inventory.threshold.manage", serviceName: "inventory", description: "Thiết lập mức tồn kho tối thiểu" },
  { permissionCode: "report.view", serviceName: "report", description: "Xem và phân tích báo cáo doanh thu" },
  { permissionCode: "report.export", serviceName: "report", description: "Xuất tệp báo cáo doanh thu CSV" },
  { permissionCode: "law.access", serviceName: "knowledge", description: "Tra cứu văn bản luật và hỏi đáp trợ lý pháp lý" },
] as const;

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

export type TenantSummary = {
  tenantId: string;
  businessName: string;
  taxCode: string;
  phone: string | null;
  address: string | null;
  status: TenantStatus;
  timeZone: string;
  currency: string;
  serviceExpiresAt: string | null;
  authVersion: number;
  createdAt: string;
  updatedAt: string;
};

export type SecurityPolicyKey =
  | "auth.access_token_ttl_minutes"
  | "auth.refresh_token_ttl_days"
  | "auth.max_failed_attempts"
  | "auth.otp_ttl_minutes"
  | "auth.otp_max_attempts"
  | "auth.password_min_length"
  | "auth.password_history_size"
  | "auth.password_require_uppercase"
  | "auth.password_require_digit"
  | "auth.password_require_special";

export type SecurityPolicySet = {
  accessTokenTtlMinutes: number;
  refreshTokenTtlDays: number;
  maxFailedAttempts: number;
  otpTtlMinutes: number;
  otpMaxAttempts: number;
  passwordMinLength: number;
  passwordRequireUppercase: boolean;
  passwordRequireDigit: boolean;
  passwordRequireSpecial: boolean;
  passwordHistorySize: number;
};

export type SecurityPolicyEntry = {
  policyKey: string;
  value: number | boolean;
  modifiedBy: string | null;
  updatedAt: string | null;
};

export type SecurityPoliciesResponse = {
  effective: SecurityPolicySet;
  entries: SecurityPolicyEntry[];
};

export type SecurityPolicyMeta = {
  key: SecurityPolicyKey;
  effectiveField: keyof SecurityPolicySet;
  label: string;
  kind: "number" | "boolean";
  min?: number;
  max?: number;
  defaultValue: number | boolean;
};

export const SECURITY_POLICY_META: readonly SecurityPolicyMeta[] = [
  {
    key: "auth.access_token_ttl_minutes",
    effectiveField: "accessTokenTtlMinutes",
    label: "Thời hạn Access Token (phút)",
    kind: "number",
    min: 1,
    max: 1440,
    defaultValue: 15,
  },
  {
    key: "auth.refresh_token_ttl_days",
    effectiveField: "refreshTokenTtlDays",
    label: "Thời hạn Refresh Token (ngày)",
    kind: "number",
    min: 1,
    max: 365,
    defaultValue: 7,
  },
  {
    key: "auth.max_failed_attempts",
    effectiveField: "maxFailedAttempts",
    label: "Số lần đăng nhập sai tối đa",
    kind: "number",
    min: 1,
    max: 20,
    defaultValue: 5,
  },
  {
    key: "auth.otp_ttl_minutes",
    effectiveField: "otpTtlMinutes",
    label: "Thời hạn mã OTP (phút)",
    kind: "number",
    min: 1,
    max: 60,
    defaultValue: 15,
  },
  {
    key: "auth.otp_max_attempts",
    effectiveField: "otpMaxAttempts",
    label: "Số lần nhập OTP sai tối đa",
    kind: "number",
    min: 1,
    max: 20,
    defaultValue: 5,
  },
  {
    key: "auth.password_min_length",
    effectiveField: "passwordMinLength",
    label: "Độ dài mật khẩu tối thiểu",
    kind: "number",
    min: 6,
    max: 72,
    defaultValue: 8,
  },
  {
    key: "auth.password_history_size",
    effectiveField: "passwordHistorySize",
    label: "Số mật khẩu gần nhất không được lặp lại",
    kind: "number",
    min: 0,
    max: 24,
    defaultValue: 5,
  },
  {
    key: "auth.password_require_uppercase",
    effectiveField: "passwordRequireUppercase",
    label: "Yêu cầu ít nhất 1 chữ hoa",
    kind: "boolean",
    defaultValue: true,
  },
  {
    key: "auth.password_require_digit",
    effectiveField: "passwordRequireDigit",
    label: "Yêu cầu ít nhất 1 chữ số",
    kind: "boolean",
    defaultValue: true,
  },
  {
    key: "auth.password_require_special",
    effectiveField: "passwordRequireSpecial",
    label: "Yêu cầu ít nhất 1 ký tự đặc biệt",
    kind: "boolean",
    defaultValue: true,
  },
] as const;

export type AuditResult = "SUCCEEDED" | "FAILED";

export type AuditLogEntry = {
  auditId: string;
  tenantId: string | null;
  actorUserId: string | null;
  targetUserId: string | null;
  action: string;
  sourceService: string | null;
  result: AuditResult;
  details: Record<string, unknown> | null;
  occurredAt: string;
};

export type AuditLogPage = {
  items: AuditLogEntry[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
};

/** Staff roles a caller may create or administer (mirrors RoleHierarchy on the backend). */
export function manageableRoles(callerRole: RoleCode): RoleCode[] {
  if (callerRole === "OWNER") return ["MANAGER", "SALES_STAFF", "WAREHOUSE_STAFF"];
  if (callerRole === "MANAGER") return ["SALES_STAFF", "WAREHOUSE_STAFF"];
  return [];
}
