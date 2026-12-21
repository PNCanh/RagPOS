"use client";
import { useCallback, useEffect, useState, type FormEvent } from "react";
import { Badge, Button, Field } from "@/components/ui";
import { loginWithPassword, logoutSession, useAuthSession } from "@/lib/auth-session";
import { InventoryBalanceTab } from "@/features/inventory/balance-tab";
import { getActiveCountSession } from "@/features/inventory/count-api";
import type { SelectedCountProduct } from "@/features/inventory/count-session-panel";
import { StockLedgerTab } from "@/features/inventory/ledger-tab";
import { OwnerAlertsBar } from "@/features/inventory/owner-alerts-bar";
import { StockCountTab } from "@/features/inventory/stock-count-tab";
import { ProductCatalogTab } from "@/features/products/product-tab";
import type { CountSessionView } from "@/types/product-inventory";

import { getBalanceDetail } from "./api";
import { ReturnsTab } from "./returns-tab";

type WorkspaceTab = "returns" | "products" | "balances" | "counts" | "ledger";

export function InventoryScreen({
  initialSourceIncidentId = null,
}: {
  initialSourceIncidentId?: string | null;
} = {}) {
  const { profile, loading, authError, reload, isOwner, hasPermission } = useAuthSession();
  const [sourceIncidentId,setSourceIncidentId] = useState<string | null>(() => {
    if (initialSourceIncidentId?.trim()) return initialSourceIncidentId.trim();
    if (typeof window !== "undefined") {
      return new URLSearchParams(window.location.search).get("sourceIncidentId")?.trim() || null;
    }
    return null;
  });
  const [activeTab, setActiveTab] = useState<WorkspaceTab>(
    sourceIncidentId ? "counts" : "products",
  );
  const [ledgerProductFilter, setLedgerProductFilter] = useState<string | undefined>();
  const [selectedCountProduct, setSelectedCountProduct] = useState<SelectedCountProduct | null>(
    null,
  );
  const [activeCountSession, setActiveCountSession] = useState<CountSessionView | null>(null);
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
  const canReceive = hasPermission("inventory.return.receive");
  const canReadLedger = hasPermission("inventory.history.read");
  const canCount = hasPermission("inventory.count");
  const canApproveCount = isOwner && hasPermission("inventory.adjust.approve");
  const canViewCounts = canCount || canApproveCount || canReadLedger;

  useEffect(() => {
    if (!profile || !canCount) return;
    let active = true;
    getActiveCountSession()
      .then((res) => {
        if (active) setActiveCountSession(res.activeSession);
      })
      .catch(() => {
        // Silent banner lookup failure; session tab displays explicit error when opened.
      });
    return () => {
      active = false;
    };
  }, [profile, canCount]);

  const handleSessionChanged = useCallback((sess: CountSessionView | null) => {
    setActiveCountSession(sess);
  }, []);

  const effectiveTab: WorkspaceTab =
    activeTab === "products" && !canReadProducts
      ? canReadBalances
        ? "balances"
        : canViewCounts
          ? "counts"
          : "ledger"
      : activeTab === "balances" && !canReadBalances
        ? canReadProducts
          ? "products"
          : canViewCounts
            ? "counts"
            : "ledger"
        : activeTab === "counts" && !canViewCounts
          ? canReadProducts
            ? "products"
            : canReadBalances
              ? "balances"
              : "ledger"
          : activeTab === "ledger" && !canReadLedger
            ? canReadProducts
              ? "products"
              : canReadBalances
                ? "balances"
                : "counts"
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

  if (!canReadProducts && !canReadBalances && !canReadLedger && !canViewCounts) {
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

      {canCount && activeCountSession && activeCountSession.status === "OPEN" && effectiveTab !== "counts" && (
        <div
          role="status"
          className="row between wrap"
          style={{
            background: "#eff6ff",
            border: "1px solid #93c5fd",
            padding: 12,
            borderRadius: 8,
            gap: 8,
          }}
        >
          <span>
            Bạn đang có <strong>phiên kiểm kê đang mở</strong> ({activeCountSession.sessionId.slice(0, 8)}).
          </span>
          <Button type="button" variant="secondary" onClick={() => setActiveTab("counts")}>
            Mở phiên kiểm kê
          </Button>
        </div>
      )}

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
        {canViewCounts && (
          <button
            type="button"
            role="tab"
            aria-selected={effectiveTab === "counts"}
            className={effectiveTab === "counts" ? "selected" : ""}
            onClick={() => setActiveTab("counts")}
          >
            Kiểm kê
          </button>
        )}
        {canReceive && <button role="tab" className={effectiveTab==="returns"?"selected":""}
          aria-selected={effectiveTab==="returns"} onClick={()=>setActiveTab("returns")}>Nhận hàng trả</button>}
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
          onStartCount={(item) => {
            setSourceIncidentId(null);
            setSelectedCountProduct({
              productId: item.productId,
              sku: item.sku,
              productName: item.productName,
              unitCode: item.unitCode,
              quantityScale: item.quantityScale,
            });
            setActiveTab("counts");
          }}
          onNotify={setToast}
        />
      )}

      {effectiveTab === "counts" && canViewCounts && (
        <StockCountTab
          tenantId={tenantId}
          userId={userId}
          isOwner={isOwner}
          permissions={profile.permissions}
          initialProduct={selectedCountProduct}
          initialSourceIncidentId={sourceIncidentId}
          onClearInitialProduct={() => {
            setSelectedCountProduct(null);
            setSourceIncidentId(null);
          }}
          onInspectLedger={(productId) => {
            setLedgerProductFilter(productId);
            setActiveTab("ledger");
          }}
          onSessionChanged={handleSessionChanged}
          onHistoryChanged={() => {
            if (!canCount) return;
            void getActiveCountSession()
              .then((res) => setActiveCountSession(res.activeSession))
              .catch(() => {});
          }}
          onNotify={setToast}
        />
      )}

      {effectiveTab==="returns" && canReceive && <ReturnsTab key={tenantId+userId} tenantId={tenantId} userId={userId}/>}
      {effectiveTab === "ledger" && canReadLedger && (
        <StockLedgerTab
          receiptHistory={canReceive ? <ReturnsTab key={tenantId+userId} tenantId={tenantId} userId={userId} history
            onCount={canCount ? async (id,productId)=>{
              try {
                const {sku,productName,unitCode,quantityScale}=await getBalanceDetail(productId);
                setSelectedCountProduct({productId,sku,productName,unitCode,quantityScale});
                setSourceIncidentId(id);
                setActiveTab("counts");
              } catch {
                setToast("Không tải được sản phẩm cần kiểm kê.");
              }
            }:undefined}/> : null}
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
