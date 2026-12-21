import { api } from "@/lib/api";
import type {
  AuditLogPage,
  AuditResult,
  PermissionOverride,
  RoleCode,
  SecurityPoliciesResponse,
  StaffMember,
  StaffPermissionsResponse,
  StaffSupportResponse,
  TenantStatus,
  TenantSummary,
  UserStatus,
} from "@/types/auth";

export type CreateStaffInput = {
  fullName: string;
  email?: string | null;
  phone?: string | null;
  roleCode: RoleCode;
  temporaryPassword: string;
};

export type UpdateStaffInput = {
  fullName?: string;
  email?: string | null;
  phone?: string | null;
  roleCode?: RoleCode;
};

export type UpdateTenantInput = {
  businessName?: string;
  phone?: string | null;
  address?: string | null;
  timeZone?: string;
  currency?: string;
  serviceExpiresAt?: string | null;
  clearServiceExpiresAt?: boolean;
};

export type AuditLogQueryParams = {
  tenantId?: string;
  actorUserId?: string;
  action?: string;
  result?: AuditResult;
  from?: string;
  to?: string;
  page?: number;
  size?: number;
};

function withQuery(path: string, params: Record<string, string | number | undefined | null>): string {
  const sp = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== "") {
      sp.set(key, String(value));
    }
  }
  const qs = sp.toString();
  return qs ? `${path}?${qs}` : path;
}

export const managementApi = {
  // Staff Management & Permissions
  listStaff(params?: { roleCode?: RoleCode; status?: UserStatus; search?: string }): Promise<StaffMember[]> {
    return api.get<StaffMember[]>(
      withQuery("/api/auth/staff", {
        roleCode: params?.roleCode,
        status: params?.status,
        search: params?.search?.trim(),
      }),
    );
  },

  createStaff(body: CreateStaffInput): Promise<StaffMember> {
    return api.post<StaffMember>("/api/auth/staff", body);
  },

  updateStaff(userId: string, body: UpdateStaffInput): Promise<StaffMember> {
    return api.patch<StaffMember>(`/api/auth/staff/${userId}`, body);
  },

  lockStaff(userId: string): Promise<StaffMember> {
    return api.post<StaffMember>(`/api/auth/staff/${userId}/lock`);
  },

  disableStaff(userId: string): Promise<StaffMember> {
    return api.post<StaffMember>(`/api/auth/staff/${userId}/disable`);
  },

  getStaffPermissions(userId: string): Promise<StaffPermissionsResponse> {
    return api.get<StaffPermissionsResponse>(`/api/auth/staff/${userId}/permissions`);
  },

  replaceStaffPermissions(userId: string, overrides: PermissionOverride[]): Promise<StaffPermissionsResponse> {
    return api.put<StaffPermissionsResponse>(`/api/auth/staff/${userId}/permissions`, { overrides });
  },

  // Staff Support (FR03/UC05)
  unlockStaff(userId: string): Promise<StaffSupportResponse> {
    return api.post<StaffSupportResponse>(`/api/auth/staff/${userId}/unlock`);
  },

  resetStaffPassword(
    userId: string,
    temporaryPassword: string,
    confirmTemporaryPassword: string,
  ): Promise<StaffSupportResponse> {
    return api.post<StaffSupportResponse>(`/api/auth/staff/${userId}/reset-password`, {
      temporaryPassword,
      confirmTemporaryPassword,
    });
  },

  resetStaffPin(userId: string): Promise<StaffSupportResponse> {
    return api.post<StaffSupportResponse>(`/api/auth/staff/${userId}/reset-pin`);
  },

  // System Admin
  listTenants(params?: { status?: TenantStatus; search?: string }): Promise<TenantSummary[]> {
    return api.get<TenantSummary[]>(
      withQuery("/api/auth/admin/tenants", {
        status: params?.status,
        search: params?.search?.trim(),
      }),
    );
  },

  updateTenant(tenantId: string, body: UpdateTenantInput): Promise<TenantSummary> {
    return api.patch<TenantSummary>(`/api/auth/admin/tenants/${tenantId}`, body);
  },

  approveTenant(tenantId: string, serviceExpiresAt?: string | null): Promise<TenantSummary> {
    return api.post<TenantSummary>(
      `/api/auth/admin/tenants/${tenantId}/approve`,
      serviceExpiresAt ? { serviceExpiresAt } : undefined,
    );
  },

  lockTenant(tenantId: string): Promise<TenantSummary> {
    return api.post<TenantSummary>(`/api/auth/admin/tenants/${tenantId}/lock`);
  },

  unlockTenant(tenantId: string, serviceExpiresAt?: string | null): Promise<TenantSummary> {
    return api.post<TenantSummary>(
      `/api/auth/admin/tenants/${tenantId}/unlock`,
      serviceExpiresAt ? { serviceExpiresAt } : undefined,
    );
  },

  getSecurityPolicies(): Promise<SecurityPoliciesResponse> {
    return api.get<SecurityPoliciesResponse>("/api/auth/admin/security-policies");
  },

  updateSecurityPolicies(policies: Record<string, number | boolean>): Promise<SecurityPoliciesResponse> {
    return api.put<SecurityPoliciesResponse>("/api/auth/admin/security-policies", { policies });
  },

  queryAuditLogs(params?: AuditLogQueryParams): Promise<AuditLogPage> {
    return api.get<AuditLogPage>(
      withQuery("/api/auth/admin/audit-logs", {
        tenantId: params?.tenantId?.trim(),
        actorUserId: params?.actorUserId?.trim(),
        action: params?.action?.trim(),
        result: params?.result,
        from: params?.from,
        to: params?.to,
        page: params?.page,
        size: params?.size,
      }),
    );
  },

  queryTenantAuditLogs(params?: Omit<AuditLogQueryParams, "tenantId">): Promise<AuditLogPage> {
    return api.get<AuditLogPage>(
      withQuery("/api/auth/staff/audit-logs", {
        actorUserId: params?.actorUserId?.trim(),
        action: params?.action?.trim(),
        result: params?.result,
        from: params?.from,
        to: params?.to,
        page: params?.page,
        size: params?.size,
      }),
    );
  },
};
