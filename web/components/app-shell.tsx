"use client";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { Brand, Icon, type IconName } from "./ui";
import { useSession } from "@/features/session/provider";
import { ROLE_LABELS } from "@/types/auth";

const NAV: { href: string; label: string; icon: IconName; permissions: string[] }[] = [
  { href: "/overview", label: "Tổng quan", icon: "overview", permissions: ["report.view", "staff.read"] },
  { href: "/sales", label: "Bán hàng", icon: "cart", permissions: ["sales.order.create", "sales.order.read.all", "inventory.return.receive"] },
  { href: "/products", label: "Sản phẩm", icon: "product", permissions: ["product.manage", "sales.order.create", "inventory.read"] },
  { href: "/customers", label: "Khách hàng", icon: "users", permissions: ["customer.manage", "sales.order.create"] },
  { href: "/inventory", label: "Kho", icon: "box", permissions: ["inventory.read"] },
  { href: "/reports", label: "Báo cáo", icon: "report", permissions: ["report.view"] },
  { href: "/law", label: "Tra cứu luật", icon: "law", permissions: ["law.access"] },
  { href: "/staff", label: "Nhân sự", icon: "users", permissions: ["staff.read"] },
];

const PIN_ROLES = new Set(["MANAGER", "SALES_STAFF", "WAREHOUSE_STAFF"]);

function initials(fullName: string): string {
  const parts = fullName.trim().split(/\s+/);
  return (parts.length > 1 ? parts.at(-2)![0] + parts.at(-1)![0] : fullName.slice(0, 2)).toUpperCase();
}

export function AppShell({ children }: { children: ReactNode }) {
  const path = usePathname();
  const { user, loading, hasPermission, logout } = useSession();
  const [open, setOpen] = useState("");
  const [mobile, setMobile] = useState(false);
  const root = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const close = (event: PointerEvent) => {
      if (!(event.target as Element).closest(".dropdown-anchor")) setOpen("");
    };
    const key = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setOpen("");
        setMobile(false);
      }
    };
    document.addEventListener("pointerdown", close);
    document.addEventListener("keydown", key);
    return () => {
      document.removeEventListener("pointerdown", close);
      document.removeEventListener("keydown", key);
    };
  }, []);

  if (loading || !user) {
    return (
      <div className="app-shell">
        <main id="main-content" className="page-content">
          <section className="panel panel-body muted">Đang tải phiên làm việc…</section>
        </main>
      </div>
    );
  }

  const isAdmin = user.role === "SYSTEM_ADMIN";
  const salesSection = path.startsWith("/sales") || path.startsWith("/invoices") || path.startsWith("/returns");
  const navigation = isAdmin
    ? [{ href: "/admin", label: "Quản lý Hộ Kinh Doanh", icon: "admin" as IconName, permissions: [] }]
    : NAV.filter((item) => hasPermission(...item.permissions));
  // Warehouse staff only receive returned goods, so the sales entry takes them straight there.
  const salesHome = hasPermission("sales.order.create") ? "/sales" : hasPermission("sales.order.read.own", "sales.order.read.all") ? "/invoices" : "/returns";
  const current = isAdmin
    ? "Quản trị hệ thống"
    : path.startsWith("/stores")
      ? "Hộ kinh doanh"
      : path.startsWith("/account")
        ? "Tài khoản"
        : salesSection
          ? "Bán hàng"
          : (NAV.find((item) => path.startsWith(item.href))?.label ?? "RagPOS");
  const tenantName = user.tenant?.businessName ?? user.businessName ?? "RagPOS";

  function navigate() {
    setOpen("");
    setMobile(false);
  }

  return (
    <div className="app-shell" ref={root}>
      <a href="#main-content" className="skip-link">
        Đến nội dung chính
      </a>
      {mobile && <button aria-label="Đóng menu" className="sidebar-scrim" onClick={() => setMobile(false)} />}
      <aside className={`sidebar ${mobile ? "sidebar-open" : ""}`}>
        <Link href={isAdmin ? "/admin" : "/overview"} onClick={navigate} className="brand-link">
          <Brand />
        </Link>
        {!isAdmin && (
          <div className="store-picker">
            <Link href="/stores" onClick={navigate}>
              <small>HỘ KINH DOANH</small>
              <span>{tenantName}</span>
            </Link>
          </div>
        )}
        <nav aria-label="Điều hướng chính">
          {navigation.map((item) => {
            const active = path.startsWith(item.href) || (item.href === "/sales" && salesSection);
            return (
              <div key={item.href}>
                <Link
                  href={item.href === "/sales" ? salesHome : item.href}
                  onClick={navigate}
                  aria-current={active ? "page" : undefined}
                  className={`nav-link ${active ? "active" : ""}`}
                >
                  <Icon name={item.icon} size={19} />
                  <span>{item.label}</span>
                </Link>
                {item.href === "/sales" && salesSection && (
                  <div className="subnav">
                    {hasPermission("sales.order.create") && (
                      <Link href="/sales" onClick={navigate} className={path === "/sales" ? "selected" : ""}>
                        Bán lẻ
                      </Link>
                    )}
                    {hasPermission("sales.order.read.own", "sales.order.read.all") && (
                      <Link href="/invoices" onClick={navigate} className={path.startsWith("/invoices") ? "selected" : ""}>
                        Danh sách hóa đơn
                      </Link>
                    )}
                    {hasPermission("sales.return.create", "sales.return.approve", "inventory.return.receive") && (
                      <Link href="/returns" onClick={navigate} className={path.startsWith("/returns") ? "selected" : ""}>
                        Trả hàng
                      </Link>
                    )}
                  </div>
                )}
              </div>
            );
          })}
        </nav>
        <div className="sidebar-footer">
          <div>
            <i />
            Hệ thống hoạt động
          </div>
          <small>© 2026 RagPOS</small>
        </div>
      </aside>
      <div className="app-body">
        <header className="topbar">
          <div className="row">
            <button className="icon-button mobile-menu" aria-label="Mở menu" onClick={() => setMobile(true)}>
              ☰
            </button>
            <span className="muted">{isAdmin ? "Quản trị hệ thống" : tenantName}</span>
            <span className="muted">›</span>
            <strong>{current}</strong>
          </div>
          <div className="row header-actions">
            <div className="dropdown-anchor">
              <button
                className="profile-button"
                aria-expanded={open === "account"}
                onClick={() => setOpen(open === "account" ? "" : "account")}
              >
                <span className="avatar">{initials(user.fullName)}</span>
                <strong>{user.fullName}</strong>
                <Icon name="chevron" size={14} />
              </button>
              {open === "account" && (
                <div className="dropdown account-dropdown">
                  <div className="dropdown-title">
                    <strong>{ROLE_LABELS[user.role]}</strong>
                  </div>
                  <Link href="/account" onClick={navigate}>
                    <Icon name="users" />
                    Hồ sơ
                  </Link>
                  <Link href="/account/change-password" onClick={navigate}>
                    <Icon name="settings" />
                    Đổi mật khẩu
                  </Link>
                  {PIN_ROLES.has(user.role) && (
                    <Link href="/pin" onClick={navigate}>
                      <Icon name="lock" />
                      Khóa màn hình POS
                    </Link>
                  )}
                  <button
                    onClick={() => {
                      setOpen("");
                      void logout();
                    }}
                  >
                    <Icon name="logout" />
                    Đăng xuất
                  </button>
                </div>
              )}
            </div>
          </div>
        </header>
        <main id="main-content" className="page-content">
          {children}
        </main>
      </div>
    </div>
  );
}
