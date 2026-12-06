import { api } from "@/lib/api";
import type {
  AuditPage,
  PermissionCatalogEntry,
  PermissionOverride,
  PolicyView,
  RoleCode,
  StaffDetail,
  StaffSupportResponse,
  StaffView,
  TenantAdminView,
  TenantStatus,
} from "@/types/auth";

/** Typed calls for the staff, admin and audit endpoints of authentication-service. */
export const managementApi = {
  listStaff: () => api.get<StaffView[]>("/api/auth/staff"),
  getStaff: (userId: string) => api.get<StaffDetail>(`/api/auth/staff/${userId}`),
  permissionCatalog: () => api.get<PermissionCatalogEntry[]>("/api/auth/staff/permission-catalog"),
  createStaff: (body: {
    fullName: string;
    email: string;
    phone: string;
    role: RoleCode;
    temporaryPassword: string;
    confirmTemporaryPassword: string;
  }) => api.post<StaffView>("/api/auth/staff", body),
  updateStaff: (userId: string, body: { fullName: string; email: string; phone: string; role: RoleCode }) =>
    api.put<StaffView>(`/api/auth/staff/${userId}`, body),
  lockStaff: (userId: string) => api.post<StaffView>(`/api/auth/staff/${userId}/lock`),
  disableStaff: (userId: string) => api.post<StaffView>(`/api/auth/staff/${userId}/disable`),
  replacePermissions: (userId: string, overrides: PermissionOverride[]) =>
    api.put<StaffDetail>(`/api/auth/staff/${userId}/permissions`, { overrides }),
  unlockStaff: (userId: string) => api.post<StaffSupportResponse>(`/api/auth/staff/${userId}/unlock`),
  resetStaffPin: (userId: string) => api.post<StaffSupportResponse>(`/api/auth/staff/${userId}/reset-pin`),
  resetStaffPassword: (userId: string, body: { temporaryPassword: string; confirmTemporaryPassword: string }) =>
    api.post<StaffSupportResponse>(`/api/auth/staff/${userId}/reset-password`, body),

  listTenants: (status?: TenantStatus) =>
    api.get<TenantAdminView[]>(`/api/auth/admin/tenants${status ? `?status=${status}` : ""}`),
  approveTenant: (tenantId: string) => api.post<TenantAdminView>(`/api/auth/admin/tenants/${tenantId}/approve`),
  lockTenant: (tenantId: string) => api.post<TenantAdminView>(`/api/auth/admin/tenants/${tenantId}/lock`),
  unlockTenant: (tenantId: string) => api.post<TenantAdminView>(`/api/auth/admin/tenants/${tenantId}/unlock`),
  extendTenant: (tenantId: string, months: number) =>
    api.post<TenantAdminView>(`/api/auth/admin/tenants/${tenantId}/extend`, { months }),

  listPolicies: () => api.get<PolicyView[]>("/api/auth/admin/policies"),
  updatePolicies: (values: Record<string, number | boolean>) =>
    api.put<PolicyView[]>("/api/auth/admin/policies", values),

  audit: (params: { page?: number; size?: number; action?: string; result?: string; tenantId?: string }) => {
    const query = new URLSearchParams();
    if (params.page) query.set("page", String(params.page));
    if (params.size) query.set("size", String(params.size));
    if (params.action) query.set("action", params.action);
    if (params.result) query.set("result", params.result);
    if (params.tenantId) query.set("tenantId", params.tenantId);
    const suffix = query.toString();
    return api.get<AuditPage>(`/api/auth/audit${suffix ? `?${suffix}` : ""}`);
  },
};
