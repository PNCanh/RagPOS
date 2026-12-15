"use client";
import { useEffect, useState, type FormEvent } from "react";
import { Badge, Button, Field } from "@/components/ui";
import { loginWithPassword, logoutSession, useAuthSession } from "@/lib/auth-session";
import { InventoryBalanceTab } from "@/features/inventory/balance-tab";
import { StockLedgerTab } from "@/features/inventory/ledger-tab";
import { OwnerAlertsBar } from "@/features/inventory/owner-alerts-bar";
import { ProductCatalogTab } from "@/features/products/product-tab";

type WorkspaceTab = "products" | "balances" | "ledger";

export function InventoryScreen() {
  const { profile, loading, authError, reload, isOwner, hasPermission } = useAuthSession();
  const [activeTab, setActiveTab] = useState<WorkspaceTab>("products");
  const [ledgerProductFilter, setLedgerProductFilter] = useState<string | undefined>();
  const [toast, setToast] = useState("");

  // Quick real auth login form when cookie session isn't established yet
  const [loginId, setLoginId] = useState("");
  const [password, setPassword] = useState("");
  const [loginBusy, setLoginBusy] = useState(false);
  const [loginError, setLoginError] = useState("");

  useEffect(() => {
    if (!toast) return;
    const timer = setTimeout(() => setToast(""), 5000);
    return () => clearTimeout(timer);
  }, [toast]);

  const canReadProducts = hasPermission("product.read");
  const canReadBalances = hasPermission("inventory.read");
  const canReadLedger = hasPermission("inventory.history.read");

  const effectiveTab: WorkspaceTab =
    activeTab === "products" && !canReadProducts
      ? canReadBalances
        ? "balances"
        : "ledger"
      : activeTab === "balances" && !canReadBalances
        ? canReadProducts
          ? "products"
          : "ledger"
        : activeTab === "ledger" && !canReadLedger
          ? canReadProducts
            ? "products"
            : "balances"
          : activeTab;

  async function handleSignIn(event: FormEvent) {
    event.preventDefault();
    if (loginBusy) return;
    setLoginBusy(true);
    setLoginError("");
    try {
      await loginWithPassword(loginId.trim(), password);
      await reload();
    } catch (err) {
      setLoginError(err instanceof Error ? err.message : "Đăng nhập thất bại.");
    } finally {
      setLoginBusy(false);
    }
  }

  if (loading) {
    return (
      <section className="panel panel-body">
        <p className="muted">Đang xác thực phiên làm việc từ hệ thống...</p>
      </section>
    );
  }

  if (!profile) {
    return (
      <section className="panel panel-body stack" style={{ maxWidth: 460 }}>
        <h1>Yêu cầu đăng nhập</h1>
        <p className="muted">
          {authError || "Phiên đăng nhập chưa hoạt động. Đăng nhập bằng tài khoản RagPOS để sử dụng phân hệ Sản phẩm & Kho."}
        </p>
        <form className="stack" onSubmit={handleSignIn}>
          <Field
            label="Email hoặc số điện thoại"
            value={loginId}
            onChange={(e) => setLoginId(e.target.value)}
            placeholder="owner@example.com"
            required
          />
          <Field
            label="Mật khẩu"
            type="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            placeholder="Nhập mật khẩu..."
            required
          />
          {loginError && (
            <p className="form-error" role="alert">
              {loginError}
            </p>
          )}
          <Button type="submit" disabled={loginBusy}>
            {loginBusy ? "Đang đăng nhập..." : "Đăng nhập"}
          </Button>
        </form>
      </section>
    );
  }

  if (!canReadProducts && !canReadBalances && !canReadLedger) {
    return (
      <section className="panel panel-body stack">
        <h1>Không có quyền truy cập</h1>
        <p className="muted">
          Tài khoản {profile.fullName || profile.email} ({profile.role}) chưa được cấp quyền xem
          Sản phẩm hoặc Tồn kho.
        </p>
      </section>
    );
  }

  const tenantId = profile.tenantId ?? "no-tenant";
  const userId = profile.userId;

  return (
    <div className="stack">
      <div className="row between wrap">
        <div className="row wrap" style={{ gap: 8 }}>
          <Badge tone="blue">{profile.role}</Badge>
          <strong>{profile.businessName || "Hộ kinh doanh"}</strong>
          <span className="muted">· {profile.fullName || profile.email}</span>
        </div>
        <div className="row" style={{ gap: 8 }}>
          <Button variant="secondary" onClick={() => void reload()}>
            Đồng bộ phiên
          </Button>
          <Button
            variant="secondary"
            onClick={async () => {
              await logoutSession().catch(() => {});
              await reload();
            }}
          >
            Đăng xuất
          </Button>
        </div>
      </div>

      <OwnerAlertsBar isOwner={isOwner} sessionKey={`${tenantId}:${userId}`} onNotify={setToast} />

      <div className="tabs" role="tablist" aria-label="Phân hệ Sản phẩm và Kho">
        {canReadProducts && (
          <button
            type="button"
            role="tab"
            aria-selected={effectiveTab === "products"}
            className={effectiveTab === "products" ? "selected" : ""}
            onClick={() => setActiveTab("products")}
          >
            Sản phẩm & Danh mục
          </button>
        )}
        {canReadBalances && (
          <button
            type="button"
            role="tab"
            aria-selected={effectiveTab === "balances"}
            className={effectiveTab === "balances" ? "selected" : ""}
            onClick={() => setActiveTab("balances")}
          >
            Tồn kho & Phiếu kho
          </button>
        )}
        {canReadLedger && (
          <button
            type="button"
            role="tab"
            aria-selected={effectiveTab === "ledger"}
            className={effectiveTab === "ledger" ? "selected" : ""}
            onClick={() => setActiveTab("ledger")}
          >
            Sổ biến động kho
          </button>
        )}
      </div>

      {effectiveTab === "products" && canReadProducts && (
        <ProductCatalogTab
          tenantId={tenantId}
          userId={userId}
          permissions={profile.permissions}
          onNotify={setToast}
        />
      )}

      {effectiveTab === "balances" && canReadBalances && (
        <InventoryBalanceTab
          tenantId={tenantId}
          userId={userId}
          isOwner={isOwner}
          permissions={profile.permissions}
          onInspectLedger={(productId) => {
            setLedgerProductFilter(productId);
            setActiveTab("ledger");
          }}
          onNotify={setToast}
        />
      )}

      {effectiveTab === "ledger" && canReadLedger && (
        <StockLedgerTab
          tenantId={tenantId}
          userId={userId}
          isOwner={isOwner}
          initialProductId={ledgerProductFilter}
          onClearProductFilter={() => setLedgerProductFilter(undefined)}
          onNotify={setToast}
        />
      )}

      {toast && (
        <div role="status" className="toast">
          <span>{toast}</span>
          <button aria-label="Đóng thông báo" onClick={() => setToast("")}>
            ×
          </button>
        </div>
      )}
    </div>
  );
}
