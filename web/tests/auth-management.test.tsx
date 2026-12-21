import React from "react";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { UserProfile } from "@/types/auth";

const mockReplace = vi.fn();
let mockPathname = "/sales";

vi.mock("next/navigation", () => ({
  usePathname: () => mockPathname,
  useRouter: () => ({
    replace: mockReplace,
    push: vi.fn(),
    refresh: vi.fn(),
  }),
}));

vi.mock("next/link", () => ({
  default: ({
    href,
    children,
    ...props
  }: {
    href: string;
    children: React.ReactNode;
    [key: string]: unknown;
  }) => (
    <a href={href} {...props}>
      {children}
    </a>
  ),
}));

import { Access } from "@/components/access";
import { managementApi } from "@/features/management/api";
import { StaffScreen } from "@/features/management/screens";
import { SessionProvider } from "@/features/session/provider";
import { api, ApiRequestError } from "@/lib/api";
import { loginWithPassword } from "@/lib/auth-session";

function jsonResponse(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function makeUser(overrides: Partial<UserProfile> = {}): UserProfile {
  return {
    userId: "user-1",
    tenantId: "tenant-1",
    businessName: "Tạp hóa Minh Anh",
    fullName: "Nguyễn Văn A",
    email: "a@minhanh.vn",
    phone: "0901234567",
    role: "SALES_STAFF",
    permissions: ["sales.order.create", "sales.order.read.own"],
    mustChangePassword: false,
    mustSetupPin: false,
    ...overrides,
  };
}

describe("Web Auth, Session, Access & Management Integration", () => {
  const originalFetch = globalThis.fetch;

  beforeEach(() => {
    mockPathname = "/sales";
    mockReplace.mockReset();
    vi.restoreAllMocks();
  });

  afterEach(() => {
    cleanup();
    globalThis.fetch = originalFetch;
  });

  describe("web/lib/api.ts parseError", () => {
    it("reads authentication-service `code` and `fieldErrors`", async () => {
      globalThis.fetch = vi.fn(async () =>
        jsonResponse(
          {
            timestamp: "2026-12-18T10:00:00Z",
            status: 400,
            code: "VALIDATION_ERROR",
            message: "Dữ liệu không hợp lệ.",
            fieldErrors: { email: "Email không đúng định dạng." },
          },
          400,
        ),
      ) as typeof fetch;

      await expect(api.post("/api/auth/staff", {})).rejects.toSatisfy((err: unknown) => {
        expect(err).toBeInstanceOf(ApiRequestError);
        const apiErr = (err as ApiRequestError).error;
        expect(apiErr.status).toBe(400);
        expect(apiErr.errorCode).toBe("VALIDATION_ERROR");
        expect(apiErr.message).toBe("Dữ liệu không hợp lệ.");
        expect(apiErr.fieldErrors).toEqual({ email: "Email không đúng định dạng." });
        return true;
      });
    });

    it("still reads ragpos-common `errorCode`", async () => {
      globalThis.fetch = vi.fn(async () =>
        jsonResponse(
          {
            status: 409,
            errorCode: "IDEMPOTENCY_CONFLICT",
            message: "Yêu cầu bị trùng.",
          },
          409,
        ),
      ) as typeof fetch;

      await expect(api.post("/api/orders", {})).rejects.toSatisfy((err: unknown) => {
        expect(err).toBeInstanceOf(ApiRequestError);
        const apiErr = (err as ApiRequestError).error;
        expect(apiErr.errorCode).toBe("IDEMPOTENCY_CONFLICT");
        expect(apiErr.message).toBe("Yêu cầu bị trùng.");
        return true;
      });
    });
  });

  describe("web/lib/auth-session.ts loginWithPassword", () => {
    it("sends `{ identifier, password }` to POST /api/auth/login", async () => {
      const fetchMock = vi.fn<typeof fetch>(async () => jsonResponse({ user: makeUser() }, 200));
      globalThis.fetch = fetchMock;

      await loginWithPassword("owner@minhanh.vn", "Pass@123");

      expect(fetchMock).toHaveBeenCalledTimes(1);
      const [url, init] = fetchMock.mock.calls[0];
      expect(url).toBe("/api/auth/login");
      expect(init?.method).toBe("POST");
      expect(JSON.parse(String(init?.body))).toEqual({
        identifier: "owner@minhanh.vn",
        password: "Pass@123",
      });
    });
  });

  describe("web/features/session/provider.tsx forced onboarding redirects", () => {
    it("redirects user with mustChangePassword=true from /sales to /account/change-password", async () => {
      mockPathname = "/sales";
      globalThis.fetch = vi.fn(async () =>
        jsonResponse(makeUser({ mustChangePassword: true, mustSetupPin: true })),
      ) as typeof fetch;

      render(
        <SessionProvider>
          <div>Sales Page</div>
        </SessionProvider>,
      );

      await waitFor(() => {
        expect(mockReplace).toHaveBeenCalledWith("/account/change-password");
      });
    });

    it("redirects user with mustSetupPin=true from /sales to /setup-pin", async () => {
      mockPathname = "/sales";
      globalThis.fetch = vi.fn(async () =>
        jsonResponse(makeUser({ mustChangePassword: false, mustSetupPin: true })),
      ) as typeof fetch;

      render(
        <SessionProvider>
          <div>Sales Page</div>
        </SessionProvider>,
      );

      await waitFor(() => {
        expect(mockReplace).toHaveBeenCalledWith("/setup-pin");
      });
    });

    it("does not loop-redirect when already on /account/change-password", async () => {
      mockPathname = "/account/change-password";
      globalThis.fetch = vi.fn(async () =>
        jsonResponse(makeUser({ mustChangePassword: true, mustSetupPin: true })),
      ) as typeof fetch;

      render(
        <SessionProvider>
          <div>Change Password Page</div>
        </SessionProvider>,
      );

      await waitFor(() => {
        expect(screen.getByText("Change Password Page")).toBeTruthy();
      });
      expect(mockReplace).not.toHaveBeenCalled();
    });
  });

  describe("web/components/access.tsx RBAC guard", () => {
    it("grants access by real RoleCode or permission and links denied users to homeFor(role)", async () => {
      mockPathname = "/admin";
      globalThis.fetch = vi.fn(async () =>
        jsonResponse(
          makeUser({
            role: "SALES_STAFF",
            permissions: ["sales.order.create"],
          }),
        ),
      ) as typeof fetch;

      render(
        <SessionProvider>
          <Access permissions={["tenant.manage"]} roles={["SYSTEM_ADMIN"]}>
            <div>Admin Content</div>
          </Access>
          <Access roles={["SALES_STAFF"]}>
            <div>POS Content</div>
          </Access>
          <Access permissions={["sales.order.create"]}>
            <div>Permission Content</div>
          </Access>
        </SessionProvider>,
      );

      await waitFor(() => {
        expect(screen.getByText("POS Content")).toBeTruthy();
        expect(screen.getByText("Permission Content")).toBeTruthy();
      });
      expect(screen.queryByText("Admin Content")).toBeNull();
      expect(screen.getByText("Không có quyền truy cập")).toBeTruthy();
      const homeLink = screen.getByRole("link", { name: /Về trang chính/i });
      expect(homeLink.getAttribute("href")).toBe("/sales");
    });

    it("allows SYSTEM_ADMIN to access admin route", async () => {
      mockPathname = "/admin";
      globalThis.fetch = vi.fn(async () =>
        jsonResponse(
          makeUser({
            tenantId: null,
            businessName: null,
            role: "SYSTEM_ADMIN",
            permissions: ["tenant.manage", "policy.manage", "audit.view.system"],
          }),
        ),
      ) as typeof fetch;

      render(
        <SessionProvider>
          <Access permissions={["tenant.manage"]} roles={["SYSTEM_ADMIN"]}>
            <div>Admin Dashboard</div>
          </Access>
        </SessionProvider>,
      );

      await waitFor(() => {
        expect(screen.getByText("Admin Dashboard")).toBeTruthy();
      });
    });
  });

  describe("web/features/management/api.ts endpoint contracts", () => {
    it("uses exact HTTP methods, paths, query strings, and bodies", async () => {
      const calls: { url: string; method: string; body: unknown }[] = [];
      globalThis.fetch = vi.fn(async (input, init) => {
        const url = typeof input === "string" ? input : input.toString();
        calls.push({
          url,
          method: init?.method ?? "GET",
          body: init?.body ? JSON.parse(String(init.body)) : undefined,
        });
        return jsonResponse({});
      }) as typeof fetch;

      await managementApi.updateStaff("u-1", { fullName: "Trần B", roleCode: "MANAGER" });
      await managementApi.replaceStaffPermissions("u-1", [
        { permissionCode: "report.view", effect: "ALLOW" },
      ]);
      await managementApi.resetStaffPassword("u-1", "Temp@1234", "Temp@1234");
      await managementApi.updateTenant("t-1", {
        businessName: "Hộ Minh Anh",
        clearServiceExpiresAt: true,
      });
      await managementApi.updateSecurityPolicies({
        "auth.password_min_length": 10,
        "auth.password_require_special": true,
      });
      await managementApi.queryAuditLogs({
        action: "LOGIN",
        result: "SUCCEEDED",
        page: 1,
        size: 20,
      });
      await managementApi.queryTenantAuditLogs({
        action: "STAFF_CREATE",
        result: "SUCCEEDED",
        page: 0,
        size: 20,
      });

      expect(calls).toEqual([
        {
          url: "/api/auth/staff/u-1",
          method: "PATCH",
          body: { fullName: "Trần B", roleCode: "MANAGER" },
        },
        {
          url: "/api/auth/staff/u-1/permissions",
          method: "PUT",
          body: { overrides: [{ permissionCode: "report.view", effect: "ALLOW" }] },
        },
        {
          url: "/api/auth/staff/u-1/reset-password",
          method: "POST",
          body: { temporaryPassword: "Temp@1234", confirmTemporaryPassword: "Temp@1234" },
        },
        {
          url: "/api/auth/admin/tenants/t-1",
          method: "PATCH",
          body: { businessName: "Hộ Minh Anh", clearServiceExpiresAt: true },
        },
        {
          url: "/api/auth/admin/security-policies",
          method: "PUT",
          body: {
            policies: {
              "auth.password_min_length": 10,
              "auth.password_require_special": true,
            },
          },
        },
        {
          url: "/api/auth/admin/audit-logs?action=LOGIN&result=SUCCEEDED&page=1&size=20",
          method: "GET",
          body: undefined,
        },
        {
          url: "/api/auth/staff/audit-logs?action=STAFF_CREATE&result=SUCCEEDED&page=0&size=20",
          method: "GET",
          body: undefined,
        },
      ]);
    });
  });

  describe("StaffScreen permissions modal", () => {
    it("renders catalog rows and saves ALLOW override for report.view", async () => {
      mockPathname = "/staff";
      let savedBody: unknown = null;
      globalThis.fetch = vi.fn(async (input, init) => {
        const url = typeof input === "string" ? input : input.toString();
        if (url === "/api/auth/me") {
          return jsonResponse(
            makeUser({
              userId: "owner-1",
              role: "OWNER",
              permissions: ["staff.read", "staff.permission.manage"],
            }),
          );
        }
        if (url.startsWith("/api/auth/staff?")) {
          return jsonResponse([
            {
              userId: "staff-1",
              tenantId: "tenant-1",
              fullName: "Thu ngân E2E",
              email: "staff@ragpos.test",
              phone: null,
              roleCode: "SALES_STAFF",
              status: "ACTIVE",
              mustChangePassword: false,
              mustSetupPin: false,
              pinLocked: false,
              lastLoginAt: null,
              createdAt: "2026-12-18T00:00:00Z",
            },
          ]);
        }
        if (url === "/api/auth/staff") {
          return jsonResponse([
            {
              userId: "staff-1",
              tenantId: "tenant-1",
              fullName: "Thu ngân E2E",
              email: "staff@ragpos.test",
              phone: null,
              roleCode: "SALES_STAFF",
              status: "ACTIVE",
              mustChangePassword: false,
              mustSetupPin: false,
              pinLocked: false,
              lastLoginAt: null,
              createdAt: "2026-12-18T00:00:00Z",
            },
          ]);
        }
        if (url === "/api/auth/staff/staff-1/permissions" && (!init?.method || init.method === "GET")) {
          return jsonResponse({
            userId: "staff-1",
            tenantId: "tenant-1",
            roleCode: "SALES_STAFF",
            rolePermissions: ["sales.order.create", "law.access"],
            overrides: [],
            effectivePermissions: ["sales.order.create", "law.access"],
          });
        }
        if (url === "/api/auth/staff/staff-1/permissions" && init?.method === "PUT") {
          savedBody = JSON.parse(String(init.body));
          return jsonResponse({
            userId: "staff-1",
            tenantId: "tenant-1",
            roleCode: "SALES_STAFF",
            rolePermissions: ["sales.order.create", "law.access"],
            overrides: [{ permissionCode: "report.view", effect: "ALLOW" }],
            effectivePermissions: ["sales.order.create", "law.access", "report.view"],
          });
        }
        return jsonResponse({}, 404);
      }) as typeof fetch;

      render(
        <SessionProvider>
          <StaffScreen />
        </SessionProvider>,
      );

      await waitFor(() => expect(screen.getByText("Thu ngân E2E")).toBeTruthy());
      fireEvent.click(screen.getByRole("button", { name: "Phân quyền" }));

      const reportSelect = await waitFor(() =>
        screen.getByLabelText("Ngoại lệ cho report.view") as HTMLSelectElement,
      );
      fireEvent.change(reportSelect, { target: { value: "ALLOW" } });
      fireEvent.click(screen.getByRole("button", { name: "Lưu phân quyền" }));

      await waitFor(() =>
        expect(savedBody).toEqual({
          overrides: [{ permissionCode: "report.view", effect: "ALLOW" }],
        }),
      );
    });

    it("shows Nhật ký bảo mật tab only when user holds audit.view.tenant", async () => {
      mockPathname = "/staff";
      let perms = ["staff.read"];
      globalThis.fetch = vi.fn(async (input) => {
        const url = typeof input === "string" ? input : input.toString();
        if (url === "/api/auth/me") {
          return jsonResponse(makeUser({ role: "MANAGER", permissions: perms }));
        }
        return jsonResponse([]);
      }) as typeof fetch;

      const { unmount } = render(
        <SessionProvider>
          <StaffScreen />
        </SessionProvider>,
      );

      await waitFor(() => expect(screen.getByText("Danh sách nhân sự")).toBeTruthy());
      expect(screen.queryByRole("link", { name: "Nhật ký bảo mật" })).toBeNull();
      unmount();

      perms = ["staff.read", "audit.view.tenant"];
      render(
        <SessionProvider>
          <StaffScreen />
        </SessionProvider>,
      );

      const auditTab = await waitFor(() => screen.getByRole("link", { name: "Nhật ký bảo mật" }));
      expect(auditTab.getAttribute("href")).toBe("/staff/audit");
    });
  });
});
