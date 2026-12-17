"use client";
import { useState } from "react";
import { Badge, Button } from "@/components/ui";
import { ApiError } from "@/lib/api-client";
import {
  applyApiRejectionOutcome,
  buildRecoveryStorageKey,
  inflightRecoveryStore,
  isLockedStatus,
  onDefinitiveBusinessReject,
  onLookupResult,
  onPermissionRevokedWhileUncertain,
  onSucceeded,
  onUncertainOrTransientError,
  retryUnchangedSubmit,
  type ActiveRecoveryEntry,
} from "@/lib/submission-guard";
import {
  changeProductStatus,
  createCategory,
  createProduct,
  lookupProductOperation,
  renameCategory,
  retryInitialStock,
  toggleCategoryStatus,
  updateProduct,
  type CreateProductInput,
  type UpdateProductInput,
} from "@/features/products/api";
import {
  compensateTransaction,
  createStockInVoucher,
  createStockOutVoucher,
  lookupInventoryOperation,
  updateBalanceThreshold,
} from "@/features/inventory/api";
import { recheckReservation } from "@/features/inventory/reservation-api";
import { extractExpectedResourceId } from "@/lib/use-operation-recovery";
import type { OperationStatusView } from "@/types/product-inventory";

const OP_LABELS: Record<string, string> = {
  CREATE_PRODUCT: "Tạo sản phẩm",
  UPDATE_PRODUCT: "Cập nhật sản phẩm",
  CHANGE_PRODUCT_STATUS: "Đổi trạng thái sản phẩm",
  RETRY_INITIAL_STOCK: "Thử lại tồn ban đầu",
  CREATE_CATEGORY: "Tạo danh mục",
  UPDATE_CATEGORY: "Cập nhật danh mục",
  STOCK_IN: "Phiếu nhập kho",
  STOCK_OUT: "Phiếu xuất kho",
  COMPENSATE_STOCK: "Bù giao dịch kho",
  UPDATE_THRESHOLD: "Cập nhật ngưỡng tồn kho",
  RECHECK_RESERVATION: "Đối soát giữ chỗ đơn hàng",
};

const PRODUCT_OPS = new Set([
  "CREATE_PRODUCT",
  "UPDATE_PRODUCT",
  "CHANGE_PRODUCT_STATUS",
  "RETRY_INITIAL_STOCK",
  "CREATE_CATEGORY",
  "UPDATE_CATEGORY",
]);

function isEntryAuthorized(
  opType: string,
  permissions: string[],
  isOwner: boolean,
): boolean {
  switch (opType) {
    case "CREATE_PRODUCT":
    case "UPDATE_PRODUCT":
    case "CHANGE_PRODUCT_STATUS":
    case "CREATE_CATEGORY":
    case "UPDATE_CATEGORY":
      return permissions.includes("product.manage");
    case "RETRY_INITIAL_STOCK":
      return permissions.includes("product.manage") || permissions.includes("inventory.stock_in");
    case "STOCK_IN":
      return permissions.includes("inventory.stock_in");
    case "STOCK_OUT":
      return permissions.includes("inventory.stock_out");
    case "COMPENSATE_STOCK":
    case "RECHECK_RESERVATION":
      return isOwner;
    case "UPDATE_THRESHOLD":
      return isOwner && permissions.includes("inventory.threshold.manage");
    default:
      return false;
  }
}

async function replayExactOperation(
  entry: ActiveRecoveryEntry,
  requestKey: string,
  payload: unknown,
): Promise<{ ok: boolean; statusText?: string }> {
  const p = (payload ?? {}) as Record<string, unknown>;
  const scope = entry.ctx.resourceScopeId ?? "";

  switch (entry.ctx.operationType) {
    case "CREATE_PRODUCT":
      await createProduct(payload as CreateProductInput, requestKey);
      return { ok: true };
    case "UPDATE_PRODUCT": {
      const productId = scope.startsWith("update-")
        ? scope.slice("update-".length)
        : String(p.productId ?? "");
      await updateProduct(productId, payload as UpdateProductInput, requestKey);
      return { ok: true };
    }
    case "CHANGE_PRODUCT_STATUS": {
      await changeProductStatus(
        String(p.productId),
        p.action as "discontinue" | "reactivate",
        Number(p.expectedVersion),
        requestKey,
      );
      return { ok: true };
    }
    case "RETRY_INITIAL_STOCK": {
      const productId = scope.startsWith("retry-init-")
        ? scope.slice("retry-init-".length)
        : String(p.productId ?? "");
      const res = await retryInitialStock(productId, requestKey);
      if (res.status === "SUCCEEDED") {
        return { ok: true };
      }
      return {
        ok: false,
        statusText: res.status === "FAILED" ? `FAILED:${res.lastError || ""}` : `INCOMPLETE:${res.status}`,
      };
    }
    case "CREATE_CATEGORY":
      await createCategory(String(p.categoryName), requestKey);
      return { ok: true };
    case "UPDATE_CATEGORY": {
      const categoryId = scope.startsWith("cat-")
        ? scope.slice("cat-".length)
        : String(p.categoryId ?? "");
      if (p.action === "activate" || p.action === "deactivate") {
        await toggleCategoryStatus(categoryId, p.action, requestKey);
      } else {
        await renameCategory(categoryId, String(p.categoryName), requestKey);
      }
      return { ok: true };
    }
    case "STOCK_IN":
      await createStockInVoucher(payload as Parameters<typeof createStockInVoucher>[0], requestKey);
      return { ok: true };
    case "STOCK_OUT":
      await createStockOutVoucher(payload as Parameters<typeof createStockOutVoucher>[0], requestKey);
      return { ok: true };
    case "COMPENSATE_STOCK": {
      const txId = scope.startsWith("comp-") ? scope.slice("comp-".length) : "";
      await compensateTransaction(
        txId,
        payload as Parameters<typeof compensateTransaction>[1],
        requestKey,
      );
      return { ok: true };
    }
    case "UPDATE_THRESHOLD": {
      const productId = scope.startsWith("thr-")
        ? scope.slice("thr-".length)
        : String(p.productId ?? "");
      await updateBalanceThreshold(
        productId,
        p.minimumQuantity === null ? null : Number(p.minimumQuantity),
        requestKey,
      );
      return { ok: true };
    }
    case "RECHECK_RESERVATION": {
      const reservationId = scope.startsWith("recheck-")
        ? scope.slice("recheck-".length)
        : String(p.reservationId ?? "");
      await recheckReservation(reservationId, requestKey);
      return { ok: true };
    }
    default:
      throw new Error(`Không hỗ trợ thực hiện lại ${entry.ctx.operationType}.`);
  }
}

export function PendingOperationsPanel({
  entries,
  permissions,
  isOwner,
  onEntriesChanged,
  onRefreshData,
  onNotify,
  extraActions,
}: {
  entries: ActiveRecoveryEntry[];
  permissions: string[];
  isOwner: boolean;
  onEntriesChanged: () => void;
  onRefreshData: () => Promise<void> | void;
  onNotify: (message: string) => void;
  extraActions?: React.ReactNode;
}) {
  const [busyKey, setBusyKey] = useState<string | null>(null);
  const [refreshErr, setRefreshErr] = useState<string | null>(null);

  if (entries.length === 0 && !refreshErr) {
    return null;
  }

  async function runRefreshSafe() {
    try {
      await onRefreshData();
      setRefreshErr(null);
    } catch (err) {
      setRefreshErr(
        err instanceof Error ? err.message : "Không thể tải lại dữ liệu sau khi đối chiếu.",
      );
    }
  }

  async function handleCheckStatus(entry: ActiveRecoveryEntry) {
    const keySig = buildRecoveryStorageKey(
      entry.ctx.tenantId,
      entry.ctx.userId,
      entry.ctx.operationType,
      entry.ctx.resourceScopeId,
    );
    if (!entry.state.requestKey || busyKey) return;

    if (!isEntryAuthorized(entry.ctx.operationType, permissions, isOwner)) {
      const revoked = onPermissionRevokedWhileUncertain(
        entry.state,
        "Tài khoản hiện không còn quyền kiểm tra thao tác này.",
      );
      inflightRecoveryStore.saveState(entry.ctx, revoked);
      onEntriesChanged();
      onNotify(revoked.errorMessage || "Không đủ quyền kiểm tra thao tác.");
      return;
    }

    setBusyKey(keySig);
    try {
      const expectedId = extractExpectedResourceId(
        entry.ctx.operationType,
        entry.ctx.resourceScopeId,
      );
      const lookup: OperationStatusView = PRODUCT_OPS.has(entry.ctx.operationType)
        ? await lookupProductOperation(entry.ctx.operationType, entry.state.requestKey, expectedId)
        : await lookupInventoryOperation(entry.ctx.operationType, entry.state.requestKey, expectedId);

      if (
        lookup.status === "SUCCEEDED" &&
        expectedId &&
        lookup.resourceId &&
        lookup.resourceId !== expectedId
      ) {
        onNotify("Phản hồi kiểm tra không khớp tài nguyên gốc; giữ nguyên khóa an toàn.");
        return;
      }

      const reconciled = onLookupResult(entry.state, lookup);
      if (!isLockedStatus(reconciled.status) && entry.corrupted) {
        inflightRecoveryStore.clearCorrupted(entry.ctx);
      } else {
        inflightRecoveryStore.saveState(entry.ctx, reconciled);
      }
      onEntriesChanged();

      if (reconciled.status === "RESOLVED_SUCCEEDED") {
        onNotify(
          `Đã xác nhận "${entry.state.summaryLabel || OP_LABELS[entry.ctx.operationType] || entry.ctx.operationType}" hoàn tất trên máy chủ.`,
        );
        await runRefreshSafe();
      } else if (reconciled.status === "REJECTED_EDITABLE") {
        onNotify(
          reconciled.errorMessage ||
            "Thao tác gốc đã thất bại dứt điểm. Bạn có thể thực hiện lại thao tác mới.",
        );
      } else {
        onNotify(reconciled.errorMessage || "Thao tác vẫn đang khóa đối chiếu.");
      }
    } catch (err) {
      if (err instanceof ApiError && err.rejectionClass === "AUTH_OR_PERMISSION") {
        const authLocked = applyApiRejectionOutcome(
          entry.state,
          err.rejectionClass,
          err.message,
          err.code,
          err.status,
        );
        inflightRecoveryStore.saveState(entry.ctx, authLocked);
        onEntriesChanged();
        onNotify(authLocked.errorMessage || err.message);
      } else {
        onNotify(err instanceof Error ? err.message : "Chưa kiểm tra được trạng thái thao tác.");
      }
    } finally {
      setBusyKey(null);
    }
  }

  async function handleRetryOldCommand(entry: ActiveRecoveryEntry) {
    const keySig = buildRecoveryStorageKey(
      entry.ctx.tenantId,
      entry.ctx.userId,
      entry.ctx.operationType,
      entry.ctx.resourceScopeId,
    );
    if (
      busyKey ||
      entry.state.status !== "UNCERTAIN_LOCKED" ||
      !entry.state.requestKey ||
      entry.state.canonicalPayload === null
    ) {
      return;
    }

    if (!isEntryAuthorized(entry.ctx.operationType, permissions, isOwner)) {
      const revoked = onPermissionRevokedWhileUncertain(
        entry.state,
        "Tài khoản hiện không còn quyền gửi lại thao tác này.",
      );
      inflightRecoveryStore.saveState(entry.ctx, revoked);
      onEntriesChanged();
      onNotify(revoked.errorMessage || "Không đủ quyền gửi lại thao tác.");
      return;
    }

    const submittingState = retryUnchangedSubmit(entry.state);
    inflightRecoveryStore.saveState(entry.ctx, submittingState);
    setBusyKey(keySig);
    try {
      const outcome = await replayExactOperation(
        entry,
        entry.state.requestKey,
        entry.state.canonicalPayload,
      );
      if (outcome.ok) {
        inflightRecoveryStore.saveState(entry.ctx, onSucceeded(submittingState));
        onEntriesChanged();
        onNotify(
          `Đã hoàn tất "${entry.state.summaryLabel || OP_LABELS[entry.ctx.operationType]}" bằng đúng khóa cũ.`,
        );
        await runRefreshSafe();
      } else if (outcome.statusText?.startsWith("FAILED:")) {
        const msg = outcome.statusText.slice("FAILED:".length) || "Thao tác thất bại dứt điểm.";
        inflightRecoveryStore.saveState(entry.ctx, onDefinitiveBusinessReject(submittingState, msg, "FAILED"));
        onEntriesChanged();
        onNotify(msg);
      } else {
        const locked = onUncertainOrTransientError(
          submittingState,
          "Thao tác vẫn chưa hoàn tất dứt điểm; giữ nguyên khóa.",
          "INCOMPLETE_BUSINESS_STATUS",
        );
        inflightRecoveryStore.saveState(entry.ctx, locked);
        onEntriesChanged();
      }
    } catch (err) {
      const next =
        err instanceof ApiError
          ? applyApiRejectionOutcome(
              submittingState,
              err.rejectionClass,
              err.message,
              err.code,
              err.status,
            )
          : applyApiRejectionOutcome(
              submittingState,
              "TRANSIENT_OR_UNCERTAIN",
              err instanceof Error ? err.message : "Chưa xác định được kết quả khi thử lại.",
            );
      inflightRecoveryStore.saveState(entry.ctx, next);
      onEntriesChanged();
      onNotify(next.errorMessage || "Chưa hoàn tất thử lại thao tác.");
    } finally {
      setBusyKey(null);
    }
  }

  return (
    <div className="stack" style={{ gap: 8 }}>
      {refreshErr && (
        <div
          role="alert"
          className="panel panel-body row between wrap"
          style={{ borderColor: "#93c5fd", background: "#eff6ff", gap: 8 }}
        >
          <span style={{ fontSize: 13 }}>
            <strong>Đã đối chiếu xong thao tác</strong> nhưng chưa tải lại được danh sách mới nhất:{" "}
            {refreshErr}
          </span>
          <Button type="button" variant="secondary" onClick={() => void runRefreshSafe()}>
            Tải lại danh sách
          </Button>
        </div>
      )}

      {entries.length > 0 && (
        <div
          role="alert"
          className="panel panel-body stack"
          style={{ borderColor: "#f59e0b", background: "#fffbeb", gap: 10 }}
        >
          <div className="row between wrap" style={{ gap: 8 }}>
            <strong style={{ fontSize: 13 }}>
              Có {entries.length} thao tác đang chờ đối chiếu kết quả:
            </strong>
            {extraActions}
          </div>
          <div className="stack" style={{ gap: 8 }}>
            {entries.map((entry) => {
              const keySig = buildRecoveryStorageKey(
                entry.ctx.tenantId,
                entry.ctx.userId,
                entry.ctx.operationType,
                entry.ctx.resourceScopeId,
              );
              const isBusy = busyKey === keySig;
              const authorized = isEntryAuthorized(entry.ctx.operationType, permissions, isOwner);
              const label =
                entry.state.summaryLabel ||
                OP_LABELS[entry.ctx.operationType] ||
                entry.ctx.operationType;
              const canRetryDirect =
                authorized &&
                entry.state.status === "UNCERTAIN_LOCKED" &&
                entry.state.canonicalPayload !== null;

              return (
                <div
                  key={keySig}
                  className="row between wrap"
                  style={{
                    background: "#ffffff",
                    border: "1px solid #fcd34d",
                    borderRadius: 6,
                    padding: "8px 10px",
                    gap: 8,
                  }}
                >
                  <div className="stack" style={{ gap: 2 }}>
                    <div className="row wrap" style={{ gap: 6 }}>
                      <strong style={{ fontSize: 13 }}>{label}</strong>
                      <Badge tone={entry.corrupted ? "red" : "amber"}>{entry.state.status}</Badge>
                    </div>
                    <span className="subtle">
                      {OP_LABELS[entry.ctx.operationType] || entry.ctx.operationType}
                      {entry.state.errorMessage ? ` · ${entry.state.errorMessage}` : ""}
                    </span>
                  </div>
                  <div className="row wrap" style={{ gap: 6 }}>
                    {entry.state.requestKey && (
                      <Button
                        type="button"
                        variant="secondary"
                        disabled={isBusy || !authorized}
                        onClick={() => void handleCheckStatus(entry)}
                      >
                        {isBusy ? "Đang kiểm tra..." : "Kiểm tra kết quả"}
                      </Button>
                    )}
                    {canRetryDirect && (
                      <Button
                        type="button"
                        disabled={isBusy}
                        onClick={() => void handleRetryOldCommand(entry)}
                      >
                        Thử lại đúng lệnh cũ
                      </Button>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      )}
    </div>
  );
}
