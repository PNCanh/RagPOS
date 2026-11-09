"use client";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { Brand, Icon, type IconName } from "./ui";
import { useDemo } from "@/features/demo/provider";
import { ROLE_LABELS } from "@/features/demo/data";
const NAV: { href: string; label: string; icon: IconName; roles: string[] }[] =
  [
    {
      href: "/overview",
      label: "Tổng quan",
      icon: "overview",
      roles: ["owner", "manager"],
    },
    {
      href: "/sales",
      label: "Bán hàng",
      icon: "cart",
      roles: ["owner", "manager", "cashier"],
    },
    {
      href: "/inventory",
      label: "Kho",
      icon: "box",
      roles: ["owner", "manager", "stock"],
    },
    {
      href: "/reports",
      label: "Báo cáo",
      icon: "report",
      roles: ["owner", "manager"],
    },
    {
      href: "/law",
      label: "Tra cứu luật",
      icon: "law",
      roles: ["owner", "manager", "cashier", "stock"],
    },
    {
      href: "/staff",
      label: "Nhân sự",
      icon: "users",
      roles: ["owner", "manager"],
    },
  ];
export function AppShell({ children }: { children: ReactNode }) {
  const path = usePathname();
  const router = useRouter();
  const { role, stores, storeId, setStoreId } = useDemo();
  const [open, setOpen] = useState("");
  const [mobile, setMobile] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const close = (event: PointerEvent) => {
      if (!(event.target as Element).closest(".dropdown-anchor, .store-picker"))
        setOpen("");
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
  const isAdmin = path.startsWith("/admin");
  const salesSection =
    path.startsWith("/sales") ||
    path.startsWith("/invoices") ||
    path.startsWith("/returns");
  const navigation = isAdmin
    ? [
        {
          href: "/admin",
          label: "Quản lý Hộ Kinh Doanh",
          icon: "admin" as IconName,
          roles: [],
        },
      ]
    : NAV.filter((item) => item.roles.includes(role));
  const current = isAdmin
    ? "Quản trị hệ thống"
    : path.startsWith("/stores")
      ? "Nhân sự"
      : path.startsWith("/account")
        ? "Tài khoản"
        : salesSection
          ? "Bán hàng"
          : (NAV.find((item) => path.startsWith(item.href))?.label ?? "RagPOS");
  function navigate() {
    setOpen("");
    setMobile(false);
  }
  return (
    <div className="app-shell" ref={root}>
      <a href="#main-content" className="skip-link">
        Đến nội dung chính
      </a>
      {mobile && (
        <button
          aria-label="Đóng menu"
          className="sidebar-scrim"
          onClick={() => setMobile(false)}
        />
      )}
      <aside className={`sidebar ${mobile ? "sidebar-open" : ""}`}>
        <Link
          href={isAdmin ? "/admin" : "/overview"}
          onClick={navigate}
          className="brand-link"
        >
          <Brand />
        </Link>
        {!isAdmin && (
          <div className="store-picker">
            <button
              aria-expanded={open === "stores"}
              onClick={() => setOpen(open === "stores" ? "" : "stores")}
            >
              <small>CỬA HÀNG</small>
              <span>
                {stores.find((store) => store.id === storeId)?.name}
                <Icon name="chevron" size={14} />
              </span>
            </button>
            {open === "stores" && (
              <div className="dropdown store-dropdown">
                {stores
                  .filter((store) => store.active)
                  .map((store) => (
                    <button
                      key={store.id}
                      onClick={() => {
                        setStoreId(store.id);
                        setOpen("");
                      }}
                    >
                      {store.name}
                      {store.id === storeId && <span>✓</span>}
                    </button>
                  ))}
              </div>
            )}
          </div>
        )}
        <nav aria-label="Điều hướng chính">
          {navigation.map((item) => (
            <div key={item.href}>
              <Link
                href={item.href}
                onClick={navigate}
                aria-current={
                  path.startsWith(item.href) ||
                  (item.href === "/sales" && salesSection)
                    ? "page"
                    : undefined
                }
                className={`nav-link ${path.startsWith(item.href) || (item.href === "/sales" && salesSection) ? "active" : ""}`}
              >
                <Icon name={item.icon} size={19} />
                <span>{item.label}</span>
              </Link>
              {item.href === "/sales" && salesSection && (
                <div className="subnav">
                  <Link
                    href="/sales"
                    onClick={navigate}
                    className={path === "/sales" ? "selected" : ""}
                  >
                    Bán lẻ
                  </Link>
                  <Link
                    href="/invoices"
                    onClick={navigate}
                    className={path.startsWith("/invoices") ? "selected" : ""}
                  >
                    Danh sách hóa đơn
                  </Link>
                  <Link
                    href="/returns"
                    onClick={navigate}
                    className={path.startsWith("/returns") ? "selected" : ""}
                  >
                    Trả hàng
                  </Link>
                </div>
              )}
            </div>
          ))}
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
            <button
              className="icon-button mobile-menu"
              aria-label="Mở menu"
              onClick={() => setMobile(true)}
            >
              ☰
            </button>
            <span className="muted">
              {isAdmin ? "Quản trị hệ thống" : "RagPOS Demo"}
            </span>
            <span className="muted">›</span>
            <strong>{current}</strong>
          </div>
          <div className="row header-actions">
            <div className="dropdown-anchor">
              <button
                className="icon-button"
                aria-label="Thông báo"
                aria-expanded={open === "notifications"}
                onClick={() =>
                  setOpen(open === "notifications" ? "" : "notifications")
                }
              >
                <Icon name="bell" size={20} />
                <span className="notification-dot" />
              </button>
              {open === "notifications" && (
                <div className="dropdown notifications">
                  <div className="dropdown-title">
                    <strong>Thông báo</strong>
                    <span className="badge badge-blue">3 mới</span>
                  </div>
                  {[
                    {
                      title: "Đơn hàng mới",
                      text: "ĐH-0120 đã được tạo lúc 14:32",
                      href: "/invoices/120",
                      icon: "receipt" as IconName,
                    },
                    {
                      title: "Cảnh báo tồn kho",
                      text: "Sản phẩm D còn 8 và Sản phẩm E hết hàng",
                      href: "/inventory",
                      icon: "box" as IconName,
                    },
                    {
                      title: "Báo cáo doanh thu",
                      text: "Dữ liệu 7 ngày đã sẵn sàng để xem",
                      href: "/reports",
                      icon: "report" as IconName,
                    },
                  ].map((item) => (
                    <Link href={item.href} onClick={navigate} key={item.title}>
                      <Icon name={item.icon} />
                      <span>
                        <strong>{item.title}</strong>
                        <small>{item.text}</small>
                      </span>
                    </Link>
                  ))}
                </div>
              )}
            </div>
            <span className="header-divider" />
            <div className="dropdown-anchor">
              <button
                className="profile-button"
                aria-expanded={open === "account"}
                onClick={() => setOpen(open === "account" ? "" : "account")}
              >
                <span className="avatar">
                  {isAdmin
                    ? "A"
                    : role === "owner"
                      ? "CH"
                      : role === "manager"
                        ? "QL"
                        : "NV"}
                </span>
                <strong>{isAdmin ? "Admin" : ROLE_LABELS[role]}</strong>
                <Icon name="chevron" size={14} />
              </button>
              {open === "account" && (
                <div className="dropdown account-dropdown">
                  <div className="dropdown-title">
                    <strong>{ROLE_LABELS[role]}</strong>
                  </div>
                  <Link href="/account" onClick={navigate}>
                    <Icon name="users" />
                    Hồ sơ
                  </Link>
                  <Link href="/account/change-password" onClick={navigate}>
                    <Icon name="settings" />
                    Đổi mật khẩu
                  </Link>
                  <Link href="/pin" onClick={navigate}>
                    <Icon name="lock" />
                    Khóa màn hình POS
                  </Link>
                  <Link href="/demo" onClick={navigate}>
                    Chọn vai trò xem thử
                  </Link>
                  <button
                    onClick={() => {
                      setOpen("");
                      router.push("/login");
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
