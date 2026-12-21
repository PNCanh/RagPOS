"use client";
import { useState } from "react";
import { PageHeading } from "@/components/ui";
import { AdjustmentQueuePanel } from "@/features/inventory/adjustment-queue-panel";
import { CountHistoryPanel } from "@/features/inventory/count-history-panel";
import {
  CountSessionPanel,
  type RecountTarget,
  type SelectedCountProduct,
} from "@/features/inventory/count-session-panel";
import type { CountSessionView } from "@/types/product-inventory";

type CountSubTab = "session" | "queue" | "history";

export function StockCountTab({
  tenantId,
  userId,
  isOwner,
  permissions,
  initialProduct = null,
  initialSourceIncidentId = null,
  onClearInitialProduct,
  onInspectLedger,
  onSessionChanged,
  onHistoryChanged,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  isOwner: boolean;
  permissions: string[];
  initialProduct?: SelectedCountProduct | null;
  initialSourceIncidentId?: string | null;
  onClearInitialProduct?: () => void;
  onInspectLedger?: (productId: string) => void;
  onSessionChanged: (activeSession: CountSessionView | null) => void;
  onHistoryChanged?: () => void;
  onNotify: (msg: string) => void;
}) {
  const canCount = permissions.includes("inventory.count");
  const canApprove = isOwner && permissions.includes("inventory.adjust.approve");
  const canHistory =
    canCount || canApprove || permissions.includes("inventory.history.read");
  const canReadLedger = permissions.includes("inventory.history.read");

  const [subTab, setSubTab] = useState<CountSubTab>(() =>
    (initialProduct || initialSourceIncidentId) && canCount
      ? "session"
      : canCount
        ? "session"
        : canApprove
          ? "queue"
          : "history",
  );
  const [recountTarget, setRecountTarget] = useState<RecountTarget | null>(null);

  const effectiveSubTab: CountSubTab =
    subTab === "session" && !canCount
      ? canApprove
        ? "queue"
        : "history"
      : subTab === "queue" && !canApprove
        ? canCount
          ? "session"
          : "history"
        : subTab === "history" && !canHistory
          ? canCount
            ? "session"
            : "queue"
          : subTab;

  return (
    <div className="stack">
      <PageHeading
        title="Kiểm kê tồn kho & Điều chỉnh"
        description="Thực hiện kiểm kê mù từng sản phẩm, duyệt chênh lệch bởi Chủ hộ khác và theo dõi lịch sử phiên kiểm kê."
      />

      <div className="tabs" role="tablist" aria-label="Chức năng kiểm kê">
        {canCount && (
          <button
            type="button"
            role="tab"
            aria-selected={effectiveSubTab === "session"}
            className={effectiveSubTab === "session" ? "selected" : ""}
            onClick={() => setSubTab("session")}
          >
            Đếm hàng &amp; Phiên đang mở
          </button>
        )}
        {canApprove && (
          <button
            type="button"
            role="tab"
            aria-selected={effectiveSubTab === "queue"}
            className={effectiveSubTab === "queue" ? "selected" : ""}
            onClick={() => setSubTab("queue")}
          >
            Chờ duyệt điều chỉnh
          </button>
        )}
        {canHistory && (
          <button
            type="button"
            role="tab"
            aria-selected={effectiveSubTab === "history"}
            className={effectiveSubTab === "history" ? "selected" : ""}
            onClick={() => setSubTab("history")}
          >
            Lịch sử kiểm kê &amp; Yêu cầu
          </button>
        )}
      </div>

      {effectiveSubTab === "session" && canCount && (
        <CountSessionPanel
          useBalanceCatalog={permissions.includes("inventory.read") && !permissions.includes("product.read")}
          tenantId={tenantId}
          userId={userId}
          canCount={canCount}
          initialProduct={initialProduct}
          recountTarget={recountTarget}
          sourceIncidentId={initialSourceIncidentId}
          onClearRecountTarget={() => {
            setRecountTarget(null);
            onClearInitialProduct?.();
          }}
          onSessionChanged={onSessionChanged}
          onCompletedViewHistory={() => setSubTab("history")}
          onNotify={onNotify}
        />
      )}

      {effectiveSubTab === "queue" && canApprove && (
        <AdjustmentQueuePanel
          tenantId={tenantId}
          userId={userId}
          canApprove={canApprove}
          onNotify={onNotify}
        />
      )}

      {effectiveSubTab === "history" && canHistory && (
        <CountHistoryPanel
          canReceive={permissions.includes("inventory.return.receive")}
          tenantId={tenantId}
          userId={userId}
          isOwner={isOwner}
          canCount={canCount}
          canReadLedger={canReadLedger}
          onStartRecount={(target) => {
            setRecountTarget(target);
            setSubTab("session");
          }}
          onInspectLedger={onInspectLedger}
          onHistoryChanged={onHistoryChanged}
          onNotify={onNotify}
        />
      )}
    </div>
  );
}
