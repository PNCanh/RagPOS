"use client";
import { unitLabel } from "@/features/products/validation";
import { useCallback, useEffect, useRef, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Modal } from "@/components/ui";
import {
  approveAdjustment,
  listAdjustments,
  rejectAdjustment,
} from "@/features/inventory/count-api";
import { lookupInventoryOperation } from "@/features/inventory/api";
import {
  discrepancyReasonLabel,
  formatWaitingDuration,
  isOverdueAdjustment,
  mapStockCountErrorMessage,
} from "@/features/inventory/count-helpers";
import { ApiError } from "@/lib/api-client";
import { RecoveryBanner } from "@/lib/recovery-banner";
import { inflightRecoveryStore } from "@/lib/submission-guard";
import { useOperationSubmission } from "@/lib/use-operation-recovery";
import type {
  AdjustmentDecisionResult,
  AdjustmentHistoryView,
  PagedAdjustmentsView,
} from "@/types/product-inventory";

function formatSigned(value: number): string {
  return value > 0 ? `+${value}` : String(value);
}

export function AdjustmentQueuePanel({
  tenantId,
  userId,
  canApprove,
  onQueueChanged,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  canApprove: boolean;
  onQueueChanged?: () => void;
  onNotify: (msg: string) => void;
}) {
  const [page, setPage] = useState(0);
  const [data, setData] = useState<PagedAdjustmentsView | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState("");
  const [reloadTick, setReloadTick] = useState(0);

  const [focusedAdjustmentId, setFocusedAdjustmentId] = useState<string | null>(null);
  const [rejectTarget, setRejectTarget] = useState<AdjustmentHistoryView | null>(null);
  const [rejectReason, setRejectReason] = useState("");
  const [rejectInputError, setRejectInputError] = useState("");
  const [lastApprovedOutcome, setLastApprovedOutcome] = useState<{
    adjustmentId: string;
    productId: string;
    sku: string | null;
    productName: string | null;
    unitCode: string | null;
    deltaQuantity: number;
    onHandBefore: number;
    onHandAfter: number;
    reservedAfter: number;
    transactionId: string | null;
  } | null>(null);

  const pendingAdvanceRef = useRef<{ adjustmentId: string; advanceNext: boolean } | null>(null);
  const itemMetaRef = useRef<
    Map<string, { sku: string | null; productName: string | null; unitCode: string | null }>
  >(new Map());

  const activeRecoveryEntries = inflightRecoveryStore.listActiveForUser(tenantId, userId);
  const rejectEntry = activeRecoveryEntries.find(
    (e) =>
      e.ctx.operationType === "REJECT_ADJUSTMENT" &&
      e.ctx.resourceScopeId?.startsWith("reject-"),
  );
  const effectiveRejectId =
    rejectTarget?.adjustmentId ?? rejectEntry?.ctx.resourceScopeId?.slice("reject-".length) ?? null;

  const refreshQueue = useCallback(
    async (justApprovedId?: string, shouldAdvance = false) => {
      if (!canApprove) {
        setLoading(false);
        return;
      }
      setLoading(true);
      try {
        const res = await listAdjustments({ status: "PENDING", page, size: 20 });
        setData(res);
        setLoadError("");
        if (shouldAdvance) {
          const nextItem = res.items.find((item) => item.adjustmentId !== justApprovedId) ?? null;
          setFocusedAdjustmentId(nextItem?.adjustmentId ?? null);
          if (!nextItem) {
            onNotify("Không còn yêu cầu điều chỉnh chờ duyệt nào khác trong trang hiện tại.");
          }
        }
      } catch (err) {
        setLoadError(
          err instanceof ApiError
            ? mapStockCountErrorMessage(err.code, err.message)
            : "Không tải được danh sách chờ duyệt.",
        );
      } finally {
        setLoading(false);
      }
    },
    [canApprove, onNotify, page],
  );

  useEffect(() => {
    if (!canApprove) return;
    let active = true;
    listAdjustments({ status: "PENDING", page, size: 20 })
      .then((res) => {
        if (!active) return;
        setData(res);
        setLoadError("");
      })
      .catch((err) => {
        if (!active) return;
        setLoadError(
          err instanceof ApiError
            ? mapStockCountErrorMessage(err.code, err.message)
            : "Không tải được danh sách chờ duyệt.",
        );
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [canApprove, page, reloadTick]);

  const approveSub = useOperationSubmission<AdjustmentDecisionResult>({
    tenantId,
    userId,
    operationType: "APPROVE_ADJUSTMENT",
    resourceScopeId: "adjustment-approve",
    isAuthorized: canApprove,
    lookupFn: lookupInventoryOperation,
    onSuccess: async (result) => {
      const pendingAdvance = pendingAdvanceRef.current;
      const shouldAdvance =
        Boolean(pendingAdvance) &&
        pendingAdvance?.adjustmentId === result.adjustmentId &&
        Boolean(pendingAdvance?.advanceNext) &&
        result.status === "APPROVED";
      pendingAdvanceRef.current = null;
      const meta = itemMetaRef.current.get(result.adjustmentId) ?? null;
      if (
        result.status === "APPROVED" &&
        result.onHandBefore !== null &&
        result.onHandAfter !== null &&
        result.reservedAfter !== null
      ) {
        setLastApprovedOutcome({
          adjustmentId: result.adjustmentId,
          productId: result.productId,
          sku: meta?.sku ?? null,
          productName: meta?.productName ?? null,
          unitCode: meta?.unitCode ?? null,
          deltaQuantity: result.deltaQuantity,
          onHandBefore: result.onHandBefore,
          onHandAfter: result.onHandAfter,
          reservedAfter: result.reservedAfter,
          transactionId: result.transactionId,
        });
      }
      onNotify(`Đã duyệt điều chỉnh kho (${formatSigned(result.deltaQuantity)}).`);
      onQueueChanged?.();
      await refreshQueue(result.adjustmentId, shouldAdvance);
    },
    onLookupSucceeded: async (op) => {
      pendingAdvanceRef.current = null;
      onNotify(`Yêu cầu duyệt (${op.resourceId ?? ""}) đã hoàn tất trên máy chủ.`);
      onQueueChanged?.();
      await refreshQueue();
    },
    onRejected: async (err) => {
      pendingAdvanceRef.current = null;
      if (
        err.code === "ALREADY_DECIDED" ||
        err.code === "ADJUSTMENT_ALREADY_DECIDED" ||
        err.code === "ADJUSTMENT_BELOW_RESERVED" ||
        err.code === "INSUFFICIENT_AVAILABLE_FOR_ADJUSTMENT"
      ) {
        onQueueChanged?.();
        await refreshQueue();
      }
    },
  });

  const rejectSub = useOperationSubmission<AdjustmentDecisionResult>({
    tenantId,
    userId,
    operationType: "REJECT_ADJUSTMENT",
    resourceScopeId: effectiveRejectId ? `reject-${effectiveRejectId}` : null,
    isAuthorized: canApprove,
    lookupFn: lookupInventoryOperation,
    onSuccess: async () => {
      setRejectTarget(null);
      setRejectReason("");
      setRejectInputError("");
      onNotify("Đã từ chối yêu cầu điều chỉnh tồn kho.");
      onQueueChanged?.();
      await refreshQueue();
    },
    onLookupSucceeded: async () => {
      setRejectTarget(null);
      setRejectReason("");
      setRejectInputError("");
      onNotify("Yêu cầu từ chối trước đó đã hoàn tất trên máy chủ.");
      onQueueChanged?.();
      await refreshQueue();
    },
    onRejected: async (err) => {
      if (err.code === "ALREADY_DECIDED" || err.code === "ADJUSTMENT_ALREADY_DECIDED") {
        setRejectTarget(null);
        setRejectReason("");
        setRejectInputError("");
        onQueueChanged?.();
        await refreshQueue();
      }
    },
  });

  // Never wipe pendingAdvanceRef while status is SUBMITTING (D10-03).
  // Only clear on rejected/uncertain/conflict outcomes or errors.
  useEffect(() => {
    const st = approveSub.state.status;
    if (
      st === "REJECTED_EDITABLE" ||
      st === "UNCERTAIN_LOCKED" ||
      st === "CONFLICT_LOCKED" ||
      st === "CORRUPTED_RECOVERY_LOCKED" ||
      st === "SESSION_EXPIRED_UNCERTAIN" ||
      st === "PERMISSION_REVOKED_UNCERTAIN" ||
      st === "RECOVERY_PAYLOAD_MISSING" ||
      Boolean(approveSub.state.errorMessage)
    ) {
      pendingAdvanceRef.current = null;
    }
  }, [approveSub.state.status, approveSub.state.errorMessage]);

  useEffect(() => {
    if (!data?.items) return;
    for (const item of data.items) {
      itemMetaRef.current.set(item.adjustmentId, {
        sku: item.sku,
        productName: item.productName,
        unitCode: item.unitCode,
      });
    }
  }, [data]);

  if (!canApprove) {
    return (
      <section className="panel">
        <EmptyState text="Chỉ Chủ hộ có quyền inventory.adjust.approve mới có thể xem hàng đợi duyệt điều chỉnh." />
      </section>
    );
  }

  async function handleApprove(item: AdjustmentHistoryView, advanceNext: boolean) {
    if (approveSub.isBusy || approveSub.isLocked || rejectSub.isLocked) return;
    if (item.requestedBy === userId || !item.canApprove) return;
    if (
      item.currentOnHand === null ||
      item.currentReserved === null ||
      item.projectedOnHand === null ||
      item.projectedOnHand < item.currentReserved
    ) {
      return;
    }

    pendingAdvanceRef.current = { adjustmentId: item.adjustmentId, advanceNext };
    const payload = { adjustmentId: item.adjustmentId, action: "APPROVE" };
    await approveSub.submit(
      payload,
      `Duyệt điều chỉnh ${item.sku ?? item.productId.slice(0, 8)} (${formatSigned(item.deltaQuantity)})`,
      (key) => approveAdjustment(item.adjustmentId, key),
    );
  }

  async function handleConfirmReject(event: FormEvent) {
    event.preventDefault();
    if (!rejectTarget || rejectSub.isBusy || rejectSub.isLocked) return;
    const trimmed = rejectReason.trim();
    if (!trimmed) {
      setRejectInputError("Vui lòng nhập lý do từ chối yêu cầu điều chỉnh.");
      return;
    }
    if (trimmed.length > 500) {
      setRejectInputError("Lý do từ chối không được vượt quá 500 ký tự.");
      return;
    }
    setRejectInputError("");
    const payload = {
      adjustmentId: rejectTarget.adjustmentId,
      decisionReason: trimmed,
    };
    await rejectSub.submit(
      payload,
      `Từ chối điều chỉnh ${rejectTarget.sku ?? rejectTarget.productId.slice(0, 8)}`,
      (key) => rejectAdjustment(rejectTarget.adjustmentId, trimmed, key),
    );
  }

  const approveErrorText = approveSub.state.errorCode
    ? mapStockCountErrorMessage(approveSub.state.errorCode, approveSub.state.errorMessage ?? undefined)
    : approveSub.state.errorMessage ?? undefined;

  const rejectErrorText = rejectSub.state.errorCode
    ? mapStockCountErrorMessage(rejectSub.state.errorCode, rejectSub.state.errorMessage ?? undefined)
    : rejectSub.state.errorMessage ?? undefined;

  const anyLocked = approveSub.isLocked || rejectSub.isLocked;

  return (
    <div className="stack">
      {(approveSub.isLocked || approveSub.state.errorMessage || approveSub.refreshError) && (
        <RecoveryBanner
          state={approveSub.state}
          formError={approveErrorText}
          storageWarning={approveSub.storageWarning}
          refreshError={approveSub.refreshError}
          busy={approveSub.isBusy}
          onCheckStatus={() => void approveSub.checkStatus()}
          onRetryUnchanged={() =>
            void approveSub.retryUncertain((key, p) => {
              const rec = p as { adjustmentId: string };
              return approveAdjustment(rec.adjustmentId, key);
            })
          }
          onRetryRefresh={() => setReloadTick((t) => t + 1)}
        />
      )}

      {!rejectTarget && (rejectSub.isLocked || rejectSub.state.errorMessage || rejectSub.refreshError) && (
        <RecoveryBanner
          state={rejectSub.state}
          formError={rejectErrorText}
          storageWarning={rejectSub.storageWarning}
          refreshError={rejectSub.refreshError}
          busy={rejectSub.isBusy}
          onCheckStatus={() => void rejectSub.checkStatus()}
          onRetryUnchanged={() =>
            void rejectSub.retryUncertain((key, p) => {
              const rec = p as { adjustmentId: string; decisionReason: string };
              return rejectAdjustment(rec.adjustmentId, rec.decisionReason, key);
            })
          }
          onRetryRefresh={() => setReloadTick((t) => t + 1)}
        />
      )}

      {lastApprovedOutcome && (
        <section
          role="status"
          data-testid="last-approved-outcome"
          className="stack"
          style={{
            background: "#f0fdf4",
            border: "1px solid #86efac",
            padding: 12,
            borderRadius: 8,
            gap: 8,
          }}
        >
          <div className="row between wrap">
            <strong>
              Đã duyệt điều chỉnh{" "}
              {lastApprovedOutcome.sku ?? `SP (${lastApprovedOutcome.productId.slice(0, 8)})`}
              {lastApprovedOutcome.productName ? ` · ${lastApprovedOutcome.productName}` : ""}
            </strong>
            <Button
              type="button"
              variant="secondary"
              onClick={() => setLastApprovedOutcome(null)}
            >
              Đóng
            </Button>
          </div>
          <div className="row wrap" style={{ gap: 16, fontSize: 13 }}>
            <span>
              Tồn trước duyệt: <strong>{lastApprovedOutcome.onHandBefore}</strong>{" "}
              {unitLabel(lastApprovedOutcome.unitCode)}
            </span>
            <span>
              Chênh lệch áp dụng: <strong>{formatSigned(lastApprovedOutcome.deltaQuantity)}</strong>{" "}
              {unitLabel(lastApprovedOutcome.unitCode)}
            </span>
            <span>
              Tồn sau duyệt (S mới): <strong>{lastApprovedOutcome.onHandAfter}</strong>{" "}
              {unitLabel(lastApprovedOutcome.unitCode)}
            </span>
            <span>
              Đang giữ (R): <strong>{lastApprovedOutcome.reservedAfter}</strong> · Khả dụng (A):{" "}
              <strong>
                {Math.round((lastApprovedOutcome.onHandAfter - lastApprovedOutcome.reservedAfter) * 1000) /
                  1000}
              </strong>{" "}
              {unitLabel(lastApprovedOutcome.unitCode)}
            </span>
            {lastApprovedOutcome.transactionId && (
              <span className="subtle">Bút toán: {lastApprovedOutcome.transactionId}</span>
            )}
          </div>
        </section>
      )}

      <section className="panel stack">
        <div className="row between wrap">
          <div>
            <h3>Hàng đợi Chủ hộ duyệt điều chỉnh tồn kho</h3>
            <p className="subtle">
              Sắp xếp theo thứ tự chờ duyệt. Người tạo yêu cầu không thể tự duyệt; tồn dự kiến sau duyệt
              không được nhỏ hơn hàng đang giữ (R).
            </p>
          </div>
          <Button
            type="button"
            variant="secondary"
            disabled={loading}
            onClick={() => setReloadTick((t) => t + 1)}
          >
            {loading ? "Đang tải..." : "Tải lại"}
          </Button>
        </div>

        {loadError && <p className="form-error">{loadError}</p>}

        {loading && !data ? (
          <p className="muted">Đang tải danh sách chờ duyệt...</p>
        ) : !data || data.items.length === 0 ? (
          <EmptyState text="Không có yêu cầu điều chỉnh nào đang chờ duyệt." />
        ) : (
          <div className="stack">
            {data.items.map((item) => {
              const overdue = isOverdueAdjustment(item.pendingHours, item.isOverdue);
              const selfRequest = item.requestedBy === userId || !item.canApprove;
              const missingBalance =
                item.currentOnHand === null ||
                item.currentReserved === null ||
                item.projectedOnHand === null;
              const belowReserved =
                !missingBalance &&
                item.projectedOnHand !== null &&
                item.currentReserved !== null &&
                item.projectedOnHand < item.currentReserved;
              const missingProductMeta = !item.sku || !item.productName || !item.unitCode;
              const isFocused = focusedAdjustmentId === item.adjustmentId;
              const disableApprove =
                anyLocked || approveSub.isBusy || selfRequest || missingBalance || belowReserved;

              return (
                <article
                  key={item.adjustmentId}
                  data-testid={`adjustment-card-${item.adjustmentId}`}
                  style={{
                    border: isFocused ? "2px solid #2563eb" : "1px solid var(--line)",
                    background: isFocused ? "#eff6ff" : "#fff",
                    borderRadius: 10,
                    padding: 14,
                    overflowWrap: "anywhere",
                  }}
                  className="stack"
                >
                  <div className="row between wrap">
                    <div style={{ minWidth: 0 }}>
                      <strong>{item.sku ?? `SP (${item.productId.slice(0, 8)})`}</strong> ·{" "}
                      {item.productName ?? "Chưa tải được tên sản phẩm"}{" "}
                      <span className="subtle">({unitLabel(item.unitCode)})</span>
                      <div className="subtle">
                        Yêu cầu: {item.adjustmentId} · Nhân viên: {item.requestedBy} ·{" "}
                        {formatWaitingDuration(item.pendingHours)}
                      </div>
                    </div>
                    <div className="row wrap">
                      {overdue && <Badge tone="red">Quá hạn &gt; 3 ngày</Badge>}
                      <Badge tone={item.deltaQuantity >= 0 ? "green" : "amber"}>
                        Δ {formatSigned(item.deltaQuantity)} {unitLabel(item.unitCode)}
                      </Badge>
                      {item.sourceIncidentId && (
                        <Badge tone="blue">Sự cố: {item.sourceIncidentId.slice(0, 8)}</Badge>
                      )}
                      {item.recountOfAdjustmentId && (
                        <Badge tone="gray">Kiểm kê lại</Badge>
                      )}
                    </div>
                  </div>

                  <div className="row wrap" style={{ gap: 20, fontSize: 13 }}>
                    <span>
                      Tồn chốt sổ (S): <strong>{item.systemQuantity}</strong>
                    </span>
                    <span>
                      Thực tế: <strong>{item.actualQuantity}</strong>
                    </span>
                    <span>
                      Chênh lệch (read-only): <strong>{formatSigned(item.deltaQuantity)}</strong>
                    </span>
                    {missingBalance ? (
                      <span className="subtle" style={{ color: "#b45309" }}>
                        Chưa có dữ liệu tồn hiện tại (S / R / S&apos;) — vui lòng bấm Tải lại.
                      </span>
                    ) : (
                      <span>
                        Tồn hiện tại: <strong>{item.currentOnHand}</strong> · Đang giữ (R):{" "}
                        <strong>{item.currentReserved}</strong> · Dự kiến sau duyệt (S&apos;):{" "}
                        <strong>{item.projectedOnHand}</strong>
                      </span>
                    )}
                  </div>

                  <div style={{ fontSize: 13 }}>
                    <span className="subtle">Lý do: </span>
                    <strong>{discrepancyReasonLabel(item.reasonCode)}</strong>
                    {item.note ? ` — ${item.note}` : ""}
                  </div>

                  {missingProductMeta && (
                    <p className="subtle" style={{ color: "#b45309", margin: 0 }}>
                      Không tải được thông tin SKU/đơn vị từ Danh mục sản phẩm. Đang hiển thị mã sản phẩm{" "}
                      {item.productId}.
                    </p>
                  )}

                  {selfRequest && (
                    <p className="subtle" style={{ color: "#b45309", margin: 0 }}>
                      Bạn là người thực hiện phiếu kiểm kê này — cần một Chủ hộ khác duyệt.
                    </p>
                  )}

                  {belowReserved && (
                    <p className="form-error" style={{ margin: 0 }}>
                      Tồn dự kiến sau duyệt ({item.projectedOnHand}) nhỏ hơn lượng hàng đang giữ (
                      {item.currentReserved}). Cần điều chỉnh hoặc xử lý đơn hàng trước khi duyệt.
                    </p>
                  )}

                  <div className="row wrap">
                    <Button
                      type="button"
                      disabled={disableApprove}
                      onClick={() => void handleApprove(item, false)}
                    >
                      Duyệt
                    </Button>
                    <Button
                      type="button"
                      variant="secondary"
                      disabled={disableApprove}
                      onClick={() => void handleApprove(item, true)}
                    >
                      Duyệt và xem yêu cầu tiếp theo
                    </Button>
                    <Button
                      type="button"
                      variant="secondary"
                      disabled={anyLocked || rejectSub.isBusy}
                      onClick={() => {
                        setRejectTarget(item);
                        setRejectReason("");
                        setRejectInputError("");
                      }}
                    >
                      Từ chối
                    </Button>
                  </div>
                </article>
              );
            })}
          </div>
        )}

        {data && data.totalPages > 1 && (
          <div className="pagination">
            <span>
              Trang {data.page + 1} / {data.totalPages} · {data.totalElements} yêu cầu
            </span>
            <div className="row">
              <Button
                type="button"
                variant="secondary"
                disabled={page <= 0}
                onClick={() => setPage((p) => Math.max(0, p - 1))}
              >
                Trước
              </Button>
              <Button
                type="button"
                variant="secondary"
                disabled={page + 1 >= data.totalPages}
                onClick={() => setPage((p) => p + 1)}
              >
                Sau
              </Button>
            </div>
          </div>
        )}
      </section>

      {rejectTarget && (
        <Modal
          title={`Từ chối điều chỉnh · ${rejectTarget.sku ?? rejectTarget.productId.slice(0, 8)}`}
          onClose={() => {
            if (!rejectSub.isBusy) setRejectTarget(null);
          }}
        >
          <form className="stack" onSubmit={handleConfirmReject} noValidate>
            <RecoveryBanner
              state={rejectSub.state}
              formError={rejectErrorText}
              storageWarning={rejectSub.storageWarning}
              refreshError={rejectSub.refreshError}
              busy={rejectSub.isBusy}
              onCheckStatus={() => void rejectSub.checkStatus()}
              onRetryUnchanged={() =>
                void rejectSub.retryUncertain((key, p) => {
                  const rec = p as { adjustmentId: string; decisionReason: string };
                  return rejectAdjustment(rec.adjustmentId, rec.decisionReason, key);
                })
              }
              onRetryRefresh={() => setReloadTick((t) => t + 1)}
            />

            <p className="subtle">
              Chênh lệch{" "}
              <strong>
                {formatSigned(rejectTarget.deltaQuantity)} {unitLabel(rejectTarget.unitCode)}
              </strong>{" "}
              sẽ không áp dụng vào tồn kho. Nhân viên có thể mở phiên kiểm kê lại nếu cần.
            </p>

            <div className="field">
              <label htmlFor="reject-decision-reason">Lý do từ chối (bắt buộc)</label>
              <textarea
                id="reject-decision-reason"
                rows={3}
                maxLength={500}
                disabled={rejectSub.isLocked || rejectSub.isBusy}
                value={rejectReason}
                onChange={(e) => {
                  setRejectReason(e.target.value);
                  setRejectInputError("");
                  if (rejectSub.canEdit) rejectSub.markEdited();
                }}
                placeholder="Ví dụ: Chưa kiểm tra lại thùng ở kho phụ"
              />
              {rejectInputError && <span className="field-error">{rejectInputError}</span>}
            </div>

            <div className="modal-actions">
              <Button
                type="button"
                variant="secondary"
                disabled={rejectSub.isBusy}
                onClick={() => setRejectTarget(null)}
              >
                Hủy
              </Button>
              <Button type="submit" disabled={rejectSub.isBusy || rejectSub.isLocked}>
                {rejectSub.isBusy ? "Đang từ chối..." : "Xác nhận từ chối"}
              </Button>
            </div>
          </form>
        </Modal>
      )}
    </div>
  );
}
