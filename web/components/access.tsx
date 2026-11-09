"use client";
import Link from "next/link";
import { useDemo } from "@/features/demo/provider";
import type { Role } from "@/types/ragpos";
export function Access({
  roles,
  children,
}: {
  roles: Role[];
  children: React.ReactNode;
}) {
  const { role } = useDemo();
  return roles.includes(role) ? (
    children
  ) : (
    <section className="panel panel-body stack">
      <h1>Không có quyền truy cập</h1>
      <p className="muted">
        Vai trò đang xem không có quyền sử dụng chức năng này.
      </p>
      <Link href="/demo" className="text-link">
        Chọn vai trò xem thử →
      </Link>
    </section>
  );
}
