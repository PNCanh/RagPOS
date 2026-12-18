"use client";
import Link from "next/link";
import { useSession } from "@/features/session/provider";
import type { RoleCode } from "@/types/auth";
import type { Role } from "@/types/ragpos";

// Screens that still run on the demo fixtures gate by the demo role names; map the signed-in role onto them.
const DEMO_ROLE: Record<RoleCode, Role> = {
  OWNER: "owner",
  MANAGER: "manager",
  SALES_STAFF: "cashier",
  WAREHOUSE_STAFF: "stock",
  SYSTEM_ADMIN: "admin",
};

/**
 * Renders children only when the signed-in user holds one of `permissions`
 * (or, when given, one of `roles`). While the session is loading nothing is shown.
 */
export function Access({
  permissions = [],
  roles = [],
  children,
}: {
  permissions?: string[];
  roles?: (RoleCode | Role)[];
  children: React.ReactNode;
}) {
  const { user, loading, hasPermission } = useSession();
  if (loading) return <section className="panel panel-body muted">Đang tải phiên làm việc…</section>;
  if (!user) return null;
  const allowed =
    (permissions.length === 0 && roles.length === 0) ||
    hasPermission(...permissions) ||
    roles.includes(user.role) ||
    roles.includes(DEMO_ROLE[user.role]);
  return allowed ? (
    children
  ) : (
    <section className="panel panel-body stack">
      <h1>Không có quyền truy cập</h1>
      <p className="muted">Tài khoản của bạn không có quyền sử dụng chức năng này.</p>
      <Link href="/overview" className="text-link">
        Về trang chính →
      </Link>
    </section>
  );
}
