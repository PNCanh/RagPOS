"use client";
import { unitLabel } from "@/features/products/validation";
import { Fragment, useCallback, useEffect, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Modal } from "@/components/ui";
import {
  cancelCountSession,
  listAdjustments,
  listCountSessions,
  withdrawAdjustment,
} from "@/features/inventory/count-api";
import { lookupInventoryOperation } from "@/features/inventory/api";
import {
  adjustmentStatusLabel,
  countSessionStatusLabel,
  discrepancyReasonLabel,
  formatWaitingDuration,
  isOverdueAdjustment,
  mapStockCountErrorMessage,
} from "@/features/inventory/count-helpers";
import type { RecountTarget } from "@/features/inventory/count-session-panel";
import { ApiError } from "@/lib/api-client";
import { RecoveryBanner } from "@/lib/recovery-banner";
import { inflightRecoveryStore } from "@/lib/submission-guard";
import { useOperationSubmission } from "@/lib/use-operation-recovery";
import type {
  AdjustmentDecisionResult,
  AdjustmentHistoryView,
  AdjustmentStatus,
  CountSessionHistoryView,
  CountSessionStatus,
  CountSessionView,
  PagedAdjustmentsView,
  PagedSessionsView,
} from "@/types/product-inventory";

function formatSigned(value: number): string {
  return value > 0 ? `+${value}` : String(value);
}

function formatDateTime(iso: string | null | undefined): string {
  if (!iso) return "—";
  const ms = Date.parse(iso);
  if (!Number.isFinite(ms)) return iso;
  return new Date(ms).toLocaleString("vi-VN");
}

function sessionBadgeTone(status: CountSessionStatus): "blue" | "green" | "gray" | "red" {
  switch (status) {
    case "OPEN":
      return "blue";
    case "COMPLETED":
      return "green";
    case "CANCELLED":
      return "gray";
    case "EXPIRED":
      return "red";
  }
}

function adjustmentBadgeTone(status: AdjustmentStatus): "amber" | "green" | "red" | "gray" {
  switch (status) {
    case "PENDING":
      return "amber";
    case "APPROVED":
      return "green";
    case "REJECTED":
      return "red";
    case "WITHDRAWN":
      return "gray";
  }
}

import { OriginalReceipt } from "./returns-tab";

export function CountHistoryPanel({
  canReceive=false,
  tenantId,
  userId,
  isOwner,
  canCount,
  canReadLedger = false,
  onStartRecount,
  onInspectLedger,
  onHistoryChanged,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  isOwner: boolean;
  canCount: boolean;
  canReadLedger?: boolean;
  canReceive?: boolean;
  onStartRecount: (target: RecountTarget) => void;
  onInspectLedger?: (productId: string) => void;
  onHistoryChanged?: () => void;
  onNotify: (msg: string) => void;
}) {
  const [subTab, setSubTab] = useState<"sessions" | "adjustments">("sessions");

  // Sessions state
  const [sessionStatusFilter, setSessionStatusFilter] = useState<CountSessionStatus | "">("");
  const [sessionPage, setSessionPage] = useState(0);
  const [sessionsData, setSessionsData] = useState<PagedSessionsView | null>(null);
  const [sessionsLoading, setSessionsLoading] = useState(true);
  const [sessionsError, setSessionsError] = useState("");
  const [expandedSessionId, setExpandedSessionId] = useState<string | null>(null);

  // Adjustments state
  const [adjStatusFilter, setAdjStatusFilter] = useState<AdjustmentStatus | "">("");
  const [adjPage, setAdjPage] = useState(0);
  const [adjustmentsData, setAdjustmentsData] = useState<PagedAdjustmentsView | null>(null);
  const [adjustmentsLoading, setAdjustmentsLoading] = useState(true);
  const [adjustmentsError, setAdjustmentsError] = useState("");
  const [expandedAdjustmentId, setExpandedAdjustmentId] = useState<string | null>(null);

  const [reloadTick, setReloadTick] = useState(0);

  // Cancel open session modal (supports owner cancelling another staff's OPEN session with mandatory reason)
  const [cancelTarget, setCancelTarget] = useState<CountSessionHistoryView | null>(null);
  const [cancelReason, setCancelReason] = useState("");
  const [cancelInputError, setCancelInputError] = useState("");

  // Withdraw pending adjustment modal
  const [withdrawTarget, setWithdrawTarget] = useState<AdjustmentHistoryView | null>(null);
  const [withdrawReason, setWithdrawReason] = useState("");
  const [withdrawInputError, setWithdrawInputError] = useState("");

  const recoveryEntries = inflightRecoveryStore.listActiveForUser(tenantId, userId);
  const cancelRecoveryEntry = recoveryEntries.find(
    (e) =>
      e.ctx.operationType === "CANCEL_COUNT_SESSION" &&
      e.ctx.resourceScopeId?.startsWith("cancel-"),
  );
  const withdrawRecoveryEntry = recoveryEntries.find(
    (e) =>
      e.ctx.operationType === "WITHDRAW_ADJUSTMENT" &&
      e.ctx.resourceScopeId?.startsWith("withdraw-"),
  );
  const recoveredTargets = {
    cancelSessionId: cancelRecoveryEntry?.ctx.resourceScopeId?.slice("cancel-".length) || null,
    withdrawAdjId: withdrawRecoveryEntry?.ctx.resourceScopeId?.slice("withdraw-".length) || null,
  };

  const effectiveCancelId = cancelTarget?.sessionId ?? recoveredTargets.cancelSessionId;
  const effectiveWithdrawId = withdrawTarget?.adjustmentId ?? recoveredTargets.withdrawAdjId;

  const loadSessions = useCallback(async () => {
    setSessionsLoading(true);
    try {
      const res = await listCountSessions({
        status: sessionStatusFilter,
        page: sessionPage,
        size: 20,
      });
      setSessionsData(res);
      setSessionsError("");
    } catch (err) {
      setSessionsError(
        err instanceof ApiError
          ? mapStockCountErrorMessage(err.code, err.message)
          : "Không tải được lịch sử phiên kiểm kê.",
      );
    } finally {
      setSessionsLoading(false);
    }
  }, [sessionStatusFilter, sessionPage]);

  const loadAdjustments = useCallback(async () => {
    setAdjustmentsLoading(true);
    try {
      const res = await listAdjustments({
        status: adjStatusFilter,
        page: adjPage,
        size: 20,
      });
      setAdjustmentsData(res);
      setAdjustmentsError("");
    } catch (err) {
      setAdjustmentsError(
        err instanceof ApiError
          ? mapStockCountErrorMessage(err.code, err.message)
          : "Không tải được danh sách yêu cầu điều chỉnh.",
      );
    } finally {
      setAdjustmentsLoading(false);
    }
  }, [adjStatusFilter, adjPage]);

  useEffect(() => {
    let active = true;
    if (subTab === "sessions") {
      listCountSessions({ status: sessionStatusFilter, page: sessionPage, size: 20 })
        .then((res) => {
          if (!active) return;
          setSessionsData(res);
          setSessionsError("");
        })
        .catch((err) => {
          if (!active) return;
          setSessionsError(
            err instanceof ApiError
              ? mapStockCountErrorMessage(err.code, err.message)
              : "Không tải được lịch sử phiên kiểm kê.",
          );
        })
        .finally(() => {
          if (active) setSessionsLoading(false);
        });
    } else {
      listAdjustments({ status: adjStatusFilter, page: adjPage, size: 20 })
        .then((res) => {
          if (!active) return;
          setAdjustmentsData(res);
          setAdjustmentsError("");
        })
        .catch((err) => {
          if (!active) return;
          setAdjustmentsError(
            err instanceof ApiError
              ? mapStockCountErrorMessage(err.code, err.message)
              : "Không tải được danh sách yêu cầu điều chỉnh.",
          );
        })
        .finally(() => {
          if (active) setAdjustmentsLoading(false);
        });
    }
    return () => {
      active = false;
    };
  }, [subTab, sessionStatusFilter, sessionPage, adjStatusFilter, adjPage, reloadTick]);

  const cancelSub = useOperationSubmission<CountSessionView>({
    tenantId,
    userId,
    operationType: "CANCEL_COUNT_SESSION",
    resourceScopeId: effectiveCancelId ? `cancel-${effectiveCancelId}` : null,
    isAuthorized: canCount || isOwner,
    lookupFn: lookupInventoryOperation,
    onSuccess: async () => {
      setCancelTarget(null);
      setCancelReason("");
      setCancelInputError("");
      onNotify("Đã hủy phiên kiểm kê.");
      onHistoryChanged?.();
      await loadSessions();
    },
    onLookupSucceeded: async () => {
      setCancelTarget(null);
      setCancelReason("");
      onNotify("Lệnh hủy phiên trước đó đã hoàn tất trên máy chủ.");
      onHistoryChanged?.();
      await loadSessions();
    },
    onRejected: async (err) => {
      if (
        err.code === "SESSION_EXPIRED" ||
        err.code === "COUNT_SESSION_EXPIRED" ||
        err.code === "SESSION_ALREADY_CLOSED" ||
        err.code === "COUNT_SESSION_ALREADY_CLOSED"
      ) {
        setCancelTarget(null);
        setCancelReason("");
        setCancelInputError("");
        onHistoryChanged?.();
        await loadSessions();
      }
    },
  });

  const withdrawSub = useOperationSubmission<AdjustmentDecisionResult>({
    tenantId,
    userId,
    operationType: "WITHDRAW_ADJUSTMENT",
    resourceScopeId: effectiveWithdrawId ? `withdraw-${effectiveWithdrawId}` : null,
    isAuthorized: canCount,
    lookupFn: lookupInventoryOperation,
    onSuccess: async () => {
      setWithdrawTarget(null);
      setWithdrawReason("");
      setWithdrawInputError("");
      onNotify("Đã rút yêu cầu điều chỉnh. Bạn có thể kiểm kê lại nếu cần.");
      onHistoryChanged?.();
      await loadAdjustments();
    },
    onLookupSucceeded: async () => {
      setWithdrawTarget(null);
      setWithdrawReason("");
      onNotify("Lệnh rút yêu cầu trước đó đã hoàn tất trên máy chủ.");
      onHistoryChanged?.();
      await loadAdjustments();
    },
    onRejected: async (err) => {
      if (err.code === "ALREADY_DECIDED" || err.code === "ADJUSTMENT_ALREADY_DECIDED") {
        setWithdrawTarget(null);
        setWithdrawReason("");
        setWithdrawInputError("");
        onHistoryChanged?.();
        await loadAdjustments();
      }
    },
  });

  const cancelIsOtherOwnerTarget = Boolean(cancelTarget && cancelTarget.countedBy !== userId);

  async function handleConfirmCancel(event: FormEvent) {
    event.preventDefault();
    if (!cancelTarget || cancelSub.isBusy || cancelSub.isLocked) return;
    const trimmed = cancelReason.trim();
    if (cancelIsOtherOwnerTarget && !trimmed) {
      setCancelInputError("Chủ hộ hủy phiên của nhân viên khác bắt buộc phải nhập lý do.");
      return;
    }
    if (trimmed.length > 500) {
      setCancelInputError("Lý do hủy không được vượt quá 500 ký tự.");
      return;
    }
    setCancelInputError("");
    const payload = {
      sessionId: cancelTarget.sessionId,
      reason: trimmed || null,
    };
    await cancelSub.submit(
      payload,
      `Hủy phiên kiểm kê ${cancelTarget.sku ?? cancelTarget.productId.slice(0, 8)}`,
      (key) => cancelCountSession(cancelTarget.sessionId, payload.reason, key),
    );
  }

  async function handleConfirmWithdraw(event: FormEvent) {
    event.preventDefault();
    if (!withdrawTarget || withdrawSub.isBusy || withdrawSub.isLocked) return;
    const trimmed = withdrawReason.trim();
    if (!trimmed) {
      setWithdrawInputError("Vui lòng nhập lý do rút yêu cầu điều chỉnh.");
      return;
    }
    if (trimmed.length > 500) {
      setWithdrawInputError("Lý do rút yêu cầu không được vượt quá 500 ký tự.");
      return;
    }
    setWithdrawInputError("");
    const payload = {
      adjustmentId: withdrawTarget.adjustmentId,
      withdrawReason: trimmed,
    };
    await withdrawSub.submit(
      payload,
      `Rút yêu cầu điều chỉnh ${withdrawTarget.sku ?? withdrawTarget.productId.slice(0, 8)}`,
      (key) => withdrawAdjustment(withdrawTarget.adjustmentId, trimmed, key),
    );
  }

  const cancelErrorText = cancelSub.state.errorCode
    ? mapStockCountErrorMessage(cancelSub.state.errorCode, cancelSub.state.errorMessage ?? undefined)
    : cancelSub.state.errorMessage ?? undefined;

  const withdrawErrorText = withdrawSub.state.errorCode
    ? mapStockCountErrorMessage(
        withdrawSub.state.errorCode,
        withdrawSub.state.errorMessage ?? undefined,
      )
    : withdrawSub.state.errorMessage ?? undefined;

  return (
    <div className="stack">
      <div className="row between wrap">
        <div className="tabs" role="tablist" aria-label="Phân loại lịch sử kiểm kê">
          <button
            type="button"
            role="tab"
            aria-selected={subTab === "sessions"}
            className={subTab === "sessions" ? "selected" : ""}
            onClick={() => setSubTab("sessions")}
          >
            Phiên kiểm kê
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={subTab === "adjustments"}
            className={subTab === "adjustments" ? "selected" : ""}
            onClick={() => setSubTab("adjustments")}
          >
            Yêu cầu điều chỉnh
          </button>
        </div>

        <Button
          type="button"
          variant="secondary"
          onClick={() => setReloadTick((t) => t + 1)}
        >
          Tải lại
        </Button>
      </div>

      {!cancelTarget && (cancelSub.isLocked || cancelSub.state.errorMessage || cancelSub.refreshError) && (
        <RecoveryBanner
          state={cancelSub.state}
          formError={cancelErrorText}
          storageWarning={cancelSub.storageWarning}
          refreshError={cancelSub.refreshError}
          busy={cancelSub.isBusy}
          onCheckStatus={() => void cancelSub.checkStatus()}
          onRetryUnchanged={() =>
            void cancelSub.retryUncertain((key, p) => {
              const rec = p as { sessionId: string; reason: string | null };
              return cancelCountSession(rec.sessionId, rec.reason ?? null, key);
            })
          }
          onRetryRefresh={() => setReloadTick((t) => t + 1)}
        />
      )}

      {!withdrawTarget && (withdrawSub.isLocked || withdrawSub.state.errorMessage || withdrawSub.refreshError) && (
        <RecoveryBanner
          state={withdrawSub.state}
          formError={withdrawErrorText}
          storageWarning={withdrawSub.storageWarning}
          refreshError={withdrawSub.refreshError}
          busy={withdrawSub.isBusy}
          onCheckStatus={() => void withdrawSub.checkStatus()}
          onRetryUnchanged={() =>
            void withdrawSub.retryUncertain((key, p) => {
              const rec = p as { adjustmentId: string; withdrawReason: string };
              return withdrawAdjustment(rec.adjustmentId, rec.withdrawReason, key);
            })
          }
          onRetryRefresh={() => setReloadTick((t) => t + 1)}
        />
      )}

      {subTab === "sessions" && (
        <section className="panel stack">
          <div className="row between wrap">
            <h3>Lịch sử phiên kiểm kê</h3>
            <select
              aria-label="Lọc trạng thái phiên kiểm kê"
              value={sessionStatusFilter}
              onChange={(e) => {
                setSessionStatusFilter(e.target.value as CountSessionStatus | "");
                setSessionPage(0);
              }}
            >
              <option value="">Tất cả trạng thái</option>
              <option value="OPEN">Đang kiểm kê</option>
              <option value="COMPLETED">Đã hoàn thành</option>
              <option value="CANCELLED">Đã hủy</option>
              <option value="EXPIRED">Đã hết hạn</option>
            </select>
          </div>

          {sessionsError && <p className="form-error">{sessionsError}</p>}

          {sessionsLoading && !sessionsData ? (
            <p className="muted">Đang tải danh sách phiên kiểm kê...</p>
          ) : !sessionsData || sessionsData.items.length === 0 ? (
            <EmptyState text="Chưa có phiên kiểm kê nào phù hợp." />
          ) : (
            <div className="table-scroll">
              <table>
                <thead>
                  <tr>
                    <th>Sản phẩm</th>
                    <th>Trạng thái phiên</th>
                    <th>Người đếm</th>
                    <th>Kết quả đếm</th>
                    <th>Thao tác</th>
                  </tr>
                </thead>
                <tbody>
                  {sessionsData.items.map((item) => {
                    const canCancelRow =
                      item.status === "OPEN" && (item.countedBy === userId || isOwner);
                    const isExpanded = expandedSessionId === item.sessionId;
                    const missingMeta = !item.sku || !item.productName || !item.unitCode;
                    return (
                      <Fragment key={item.sessionId}>
                        <tr>
                          <td>
                            <strong>{item.sku ?? `SP (${item.productId.slice(0, 8)})`}</strong> ·{" "}
                            {item.productName ?? "Chưa tải được tên sản phẩm"}
                            <div className="subtle">
                              Phiên: {item.sessionId.slice(0, 8)} · Gia hạn {item.extensionCount}/
                              {item.maxExtensions}
                              {item.recountOfAdjustmentId
                                ? ` · Kiểm kê lại ${item.recountOfAdjustmentId.slice(0, 8)}`
                                : ""}
                              {item.sourceIncidentId
                                ? ` · Sự cố ${item.sourceIncidentId.slice(0, 8)}`
                                : ""}
                            </div>
                            {missingMeta && (
                              <div className="subtle" style={{ color: "#b45309" }}>
                                Không tải được metadata từ Danh mục — mã SP: {item.productId}
                              </div>
                            )}
                          </td>
                          <td>
                            <Badge tone={sessionBadgeTone(item.status)}>
                              {countSessionStatusLabel(item.status)}
                            </Badge>
                            {item.closedReason && (
                              <div className="subtle">Lý do: {item.closedReason}</div>
                            )}
                          </td>
                          <td>
                            <span>{item.countedBy}</span>
                            <div className="subtle">Mở: {formatDateTime(item.openedAt)}</div>
                          </td>
                          <td>
                            {item.status === "COMPLETED" &&
                            item.systemQuantity !== null &&
                            item.actualQuantity !== null &&
                            item.deltaQuantity !== null ? (
                              <div style={{ fontSize: 13 }}>
                                S: <strong>{item.systemQuantity}</strong> · Thực tế:{" "}
                                <strong>{item.actualQuantity}</strong> · Δ:{" "}
                                <strong>
                                  {formatSigned(item.deltaQuantity)} {unitLabel(item.unitCode)}
                                </strong>
                                {item.reasonCode && (
                                  <div className="subtle">
                                    {discrepancyReasonLabel(item.reasonCode)}
                                    {item.note ? ` — ${item.note}` : ""}
                                  </div>
                                )}
                              </div>
                            ) : item.status === "OPEN" ? (
                              <span className="subtle">Ẩn (đang kiểm kê mù)</span>
                            ) : (
                              <span className="subtle">Không có phiếu đếm</span>
                            )}
                          </td>
                          <td>
                            <div className="table-actions">
                              <button
                                type="button"
                                onClick={() =>
                                  setExpandedSessionId(isExpanded ? null : item.sessionId)
                                }
                              >
                                {isExpanded ? "Thu gọn" : "Xem chi tiết"}
                              </button>
                              {canCancelRow && (
                                <button
                                  type="button"
                                  disabled={cancelSub.isBusy || cancelSub.isLocked}
                                  onClick={() => {
                                    setCancelTarget(item);
                                    setCancelReason("");
                                    setCancelInputError("");
                                  }}
                                >
                                  Hủy phiên
                                </button>
                              )}
                            </div>
                          </td>
                        </tr>
                        {isExpanded && (
                          <tr data-testid={`session-detail-${item.sessionId}`}>
                            <td colSpan={5} style={{ background: "#f8fafc", padding: 12 }}>
                              <div className="stack" style={{ gap: 6, fontSize: 13 }}>
                                <div>
                                  <strong>Mã phiên đầy đủ:</strong> {item.sessionId} ·{" "}
                                  <strong>Mã sản phẩm:</strong> {item.productId} ·{" "}
                                  <strong>Đơn vị:</strong> {unitLabel(item.unitCode)}
                                </div>
                                <div>
                                  <strong>Mở lúc:</strong> {formatDateTime(item.openedAt)} ·{" "}
                                  <strong>Hạn phiên:</strong> {formatDateTime(item.expiresAt)} ·{" "}
                                  <strong>Đóng lúc:</strong> {formatDateTime(item.closedAt)}
                                </div>
                                {item.status === "CANCELLED" && (
                                  <div>
                                    <strong>Người hủy:</strong> {item.closedBy ?? "—"} ·{" "}
                                    <strong>Lý do hủy:</strong> {item.closedReason ?? "Không có"}
                                  </div>
                                )}
                                {item.status === "COMPLETED" && item.countId && (
                                  <div>
                                    <strong>Phiếu đếm:</strong> {item.countId} ·{" "}
                                    <strong>Ghi nhận lúc:</strong> {formatDateTime(item.countedAt)}
                                    {item.adjustmentId && (
                                      <>
                                        {" · "}
                                        <strong>Yêu cầu điều chỉnh:</strong> {item.adjustmentId} (
                                        {item.adjustmentStatus
                                          ? adjustmentStatusLabel(item.adjustmentStatus)
                                          : "—"}
                                        )
                                      </>
                                    )}
                                  </div>
                                )}
                                {(item.recountOfAdjustmentId ||
                                  item.recountOfCountId ||
                                  item.sourceIncidentId) && (
                                  <div>
                                    {item.recountOfAdjustmentId && (
                                      <span>
                                        <strong>Kiểm kê lại yêu cầu:</strong>{" "}
                                        {item.recountOfAdjustmentId}{" "}
                                      </span>
                                    )}
                                    {item.recountOfCountId && (
                                      <span>
                                        · <strong>Phiếu đếm gốc:</strong> {item.recountOfCountId}{" "}
                                      </span>
                                    )}
                                    {item.sourceIncidentId && (
                                      <span>
                                        · <strong>Sự cố T14:</strong> {item.sourceIncidentId} {canReceive && <OriginalReceipt id={item.sourceIncidentId}/>}
                                      </span>
                                    )}
                                  </div>
                                )}
                              </div>
                            </td>
                          </tr>
                        )}
                      </Fragment>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}

          {sessionsData && sessionsData.totalPages > 1 && (
            <div className="pagination">
              <span>
                Trang {sessionsData.page + 1} / {sessionsData.totalPages} ·{" "}
                {sessionsData.totalElements} phiên
              </span>
              <div className="row">
                <Button
                  type="button"
                  variant="secondary"
                  disabled={sessionPage <= 0}
                  onClick={() => setSessionPage((p) => Math.max(0, p - 1))}
                >
                  Trước
                </Button>
                <Button
                  type="button"
                  variant="secondary"
                  disabled={sessionPage + 1 >= sessionsData.totalPages}
                  onClick={() => setSessionPage((p) => p + 1)}
                >
                  Sau
                </Button>
              </div>
            </div>
          )}
        </section>
      )}

      {subTab === "adjustments" && (
        <section className="panel stack">
          <div className="row between wrap">
            <h3>Lịch sử yêu cầu điều chỉnh tồn kho</h3>
            <select
              aria-label="Lọc trạng thái yêu cầu điều chỉnh"
              value={adjStatusFilter}
              onChange={(e) => {
                setAdjStatusFilter(e.target.value as AdjustmentStatus | "");
                setAdjPage(0);
              }}
            >
              <option value="">Tất cả trạng thái</option>
              <option value="PENDING">Chờ duyệt</option>
              <option value="APPROVED">Đã duyệt</option>
              <option value="REJECTED">Đã từ chối</option>
              <option value="WITHDRAWN">Đã rút yêu cầu</option>
            </select>
          </div>

          {adjustmentsError && <p className="form-error">{adjustmentsError}</p>}

          {adjustmentsLoading && !adjustmentsData ? (
            <p className="muted">Đang tải danh sách yêu cầu điều chỉnh...</p>
          ) : !adjustmentsData || adjustmentsData.items.length === 0 ? (
            <EmptyState text="Không có yêu cầu điều chỉnh nào phù hợp." />
          ) : (
            <div className="table-scroll">
              <table>
                <thead>
                  <tr>
                    <th>Sản phẩm</th>
                    <th>Chênh lệch &amp; Lý do</th>
                    <th>Trạng thái</th>
                    <th>Chi tiết xử lý</th>
                    <th>Thao tác</th>
                  </tr>
                </thead>
                <tbody>
                  {adjustmentsData.items.map((item) => {
                    const overdue =
                      item.status === "PENDING" &&
                      isOverdueAdjustment(item.pendingHours, item.isOverdue);
                    // D9-01: strictly only requester with REJECTED/WITHDRAWN can recount
                    const canRecountOwn =
                      canCount &&
                      item.requestedBy === userId &&
                      (item.status === "REJECTED" || item.status === "WITHDRAWN");
                    const canWithdrawOwn =
                      item.status === "PENDING" &&
                      item.requestedBy === userId &&
                      item.canWithdraw;
                    const isExpanded = expandedAdjustmentId === item.adjustmentId;
                    const missingMeta = !item.sku || !item.productName || !item.unitCode;

                    return (
                      <Fragment key={item.adjustmentId}>
                        <tr>
                          <td>
                            <strong>{item.sku ?? `SP (${item.productId.slice(0, 8)})`}</strong> ·{" "}
                            {item.productName ?? "Chưa tải được tên sản phẩm"}
                            <div className="subtle">
                              Yêu cầu: {item.adjustmentId.slice(0, 8)} · Tạo bởi: {item.requestedBy}
                            </div>
                            <div className="subtle">Gửi lúc: {formatDateTime(item.createdAt)}</div>
                            {missingMeta && (
                              <div className="subtle" style={{ color: "#b45309" }}>
                                Không tải được metadata sản phẩm ({item.productId})
                              </div>
                            )}
                            {item.recountOfAdjustmentId && (
                              <div className="subtle">
                                Kiểm kê lại yêu cầu: {item.recountOfAdjustmentId.slice(0, 8)}
                              </div>
                            )}
                            {item.sourceIncidentId && (
                              <div className="subtle">
                                Sự cố trả hàng: {item.sourceIncidentId.slice(0, 8)} {canReceive && <OriginalReceipt id={item.sourceIncidentId}/>}
                              </div>
                            )}
                          </td>
                          <td>
                            <div>
                              S: <strong>{item.systemQuantity}</strong> · Thực tế:{" "}
                              <strong>{item.actualQuantity}</strong> · Δ:{" "}
                              <strong>
                                {formatSigned(item.deltaQuantity)} {unitLabel(item.unitCode)}
                              </strong>
                            </div>
                            <div className="subtle">
                              {discrepancyReasonLabel(item.reasonCode)}
                              {item.note ? ` — ${item.note}` : ""}
                            </div>
                          </td>
                          <td>
                            <div className="row wrap" style={{ gap: 6 }}>
                              <Badge tone={adjustmentBadgeTone(item.status)}>
                                {adjustmentStatusLabel(item.status)}
                              </Badge>
                              {overdue && <Badge tone="red">Quá hạn &gt; 3 ngày</Badge>}
                            </div>
                            {item.status === "PENDING" && (
                              <div className="subtle">{formatWaitingDuration(item.pendingHours)}</div>
                            )}
                          </td>
                          <td>
                            {item.status === "APPROVED" && (
                              <div className="subtle">
                                Duyệt bởi: {item.decidedBy ?? "—"} (
                                {formatDateTime(item.decidedAt)})
                                {item.approvedLedgerTxId
                                  ? ` · Bút toán: ${item.approvedLedgerTxId.slice(0, 8)}`
                                  : ""}
                              </div>
                            )}
                            {item.status === "REJECTED" && (
                              <div className="subtle">
                                Từ chối bởi {item.decidedBy ?? "—"} (
                                {formatDateTime(item.decidedAt)}):{" "}
                                {item.decisionReason || "Không có lý do"}
                              </div>
                            )}
                            {item.status === "WITHDRAWN" && (
                              <div className="subtle">
                                Rút lúc {formatDateTime(item.withdrawnAt)} · Lý do:{" "}
                                {item.withdrawReason || "Không có"}
                              </div>
                            )}
                            {item.status === "PENDING" && (
                              <div className="subtle">Đang chờ Chủ hộ khác phê duyệt</div>
                            )}
                          </td>
                          <td>
                            <div className="table-actions">
                              <button
                                type="button"
                                onClick={() =>
                                  setExpandedAdjustmentId(isExpanded ? null : item.adjustmentId)
                                }
                              >
                                {isExpanded ? "Thu gọn" : "Xem chi tiết"}
                              </button>
                              {canReadLedger &&
                                onInspectLedger &&
                                item.status === "APPROVED" &&
                                item.approvedLedgerTxId && (
                                  <button
                                    type="button"
                                    onClick={() => onInspectLedger(item.productId)}
                                  >
                                    Xem sổ kho
                                  </button>
                                )}
                              {canWithdrawOwn && (
                                <button
                                  type="button"
                                  disabled={withdrawSub.isBusy || withdrawSub.isLocked}
                                  onClick={() => {
                                    setWithdrawTarget(item);
                                    setWithdrawReason("");
                                    setWithdrawInputError("");
                                  }}
                                >
                                  Rút yêu cầu
                                </button>
                              )}
                              {canRecountOwn && (
                                <button
                                  type="button"
                                  onClick={() =>
                                    onStartRecount({
                                      adjustmentId: item.adjustmentId,
                                      countId: item.countId,
                                      productId: item.productId,
                                      sku: item.sku,
                                      productName: item.productName,
                                      unitCode: item.unitCode,
                                      quantityScale: item.quantityScale,
                                      sourceIncidentId: item.sourceIncidentId,
                                    })
                                  }
                                >
                                  Kiểm kê lại
                                </button>
                              )}
                            </div>
                          </td>
                        </tr>
                        {isExpanded && (
                          <tr data-testid={`adjustment-detail-${item.adjustmentId}`}>
                            <td colSpan={5} style={{ background: "#f8fafc", padding: 12 }}>
                              <div className="stack" style={{ gap: 6, fontSize: 13 }}>
                                <div>
                                  <strong>Mã yêu cầu:</strong> {item.adjustmentId} ·{" "}
                                  <strong>Phiếu đếm:</strong> {item.countId} ·{" "}
                                  <strong>Phiên:</strong> {item.sessionId}
                                </div>
                                <div>
                                  <strong>Người gửi:</strong> {item.requestedBy} ·{" "}
                                  <strong>Thời điểm đếm:</strong> {formatDateTime(item.countedAt)} ·{" "}
                                  <strong>Gửi yêu cầu:</strong> {formatDateTime(item.createdAt)}
                                </div>
                                {item.currentOnHand !== null &&
                                  item.currentReserved !== null &&
                                  item.projectedOnHand !== null && (
                                    <div>
                                      <strong>Tồn hiện tại (S):</strong> {item.currentOnHand} ·{" "}
                                      <strong>Đang giữ (R):</strong> {item.currentReserved} ·{" "}
                                      <strong>Dự kiến sau duyệt:</strong> {item.projectedOnHand}
                                    </div>
                                  )}
                                {item.approvedLedgerTxId && (
                                  <div>
                                    <strong>Mã bút toán ledger:</strong> {item.approvedLedgerTxId}
                                  </div>
                                )}
                                {(item.recountOfAdjustmentId ||
                                  item.recountOfCountId ||
                                  item.sourceIncidentId) && (
                                  <div>
                                    {item.recountOfAdjustmentId && (
                                      <span>
                                        <strong>Kiểm kê lại yêu cầu:</strong>{" "}
                                        {item.recountOfAdjustmentId}{" "}
                                      </span>
                                    )}
                                    {item.recountOfCountId && (
                                      <span>
                                        · <strong>Phiếu đếm gốc:</strong> {item.recountOfCountId}{" "}
                                      </span>
                                    )}
                                    {item.sourceIncidentId && (
                                      <span>
                                        · <strong>Sự cố trả hàng T14:</strong>{" "}
                                        {item.sourceIncidentId}
                                      </span>
                                    )}
                                  </div>
                                )}
                              </div>
                            </td>
                          </tr>
                        )}
                      </Fragment>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}

          {adjustmentsData && adjustmentsData.totalPages > 1 && (
            <div className="pagination">
              <span>
                Trang {adjustmentsData.page + 1} / {adjustmentsData.totalPages} ·{" "}
                {adjustmentsData.totalElements} yêu cầu
              </span>
              <div className="row">
                <Button
                  type="button"
                  variant="secondary"
                  disabled={adjPage <= 0}
                  onClick={() => setAdjPage((p) => Math.max(0, p - 1))}
                >
                  Trước
                </Button>
                <Button
                  type="button"
                  variant="secondary"
                  disabled={adjPage + 1 >= adjustmentsData.totalPages}
                  onClick={() => setAdjPage((p) => p + 1)}
                >
                  Sau
                </Button>
              </div>
            </div>
          )}
        </section>
      )}

      {cancelTarget && (
        <Modal
          title={`Hủy phiên kiểm kê · ${cancelTarget.sku ?? cancelTarget.productId.slice(0, 8)}`}
          onClose={() => {
            if (!cancelSub.isBusy) setCancelTarget(null);
          }}
        >
          <form className="stack" onSubmit={handleConfirmCancel} noValidate>
            <RecoveryBanner
              state={cancelSub.state}
              formError={cancelErrorText}
              storageWarning={cancelSub.storageWarning}
              refreshError={cancelSub.refreshError}
              busy={cancelSub.isBusy}
              onCheckStatus={() => void cancelSub.checkStatus()}
              onRetryUnchanged={() =>
                void cancelSub.retryUncertain((key, p) => {
                  const rec = p as { sessionId: string; reason: string | null };
                  return cancelCountSession(rec.sessionId, rec.reason ?? null, key);
                })
              }
              onRetryRefresh={() => setReloadTick((t) => t + 1)}
            />

            <div className="field">
              <label htmlFor="history-cancel-reason">
                {cancelIsOtherOwnerTarget
                  ? "Lý do hủy phiên của nhân viên (bắt buộc)"
                  : "Lý do hủy phiên (tùy chọn)"}
              </label>
              <textarea
                id="history-cancel-reason"
                rows={3}
                maxLength={500}
                disabled={cancelSub.isBusy || cancelSub.isLocked}
                value={cancelReason}
                onChange={(e) => {
                  setCancelReason(e.target.value);
                  setCancelInputError("");
                  if (cancelSub.canEdit) cancelSub.markEdited();
                }}
                placeholder="Nhập lý do hủy phiên..."
              />
              {cancelInputError && <span className="field-error">{cancelInputError}</span>}
            </div>

            <div className="modal-actions">
              <Button
                type="button"
                variant="secondary"
                disabled={cancelSub.isBusy}
                onClick={() => setCancelTarget(null)}
              >
                Quay lại
              </Button>
              <Button type="submit" disabled={cancelSub.isBusy || cancelSub.isLocked}>
                {cancelSub.isBusy ? "Đang hủy..." : "Xác nhận hủy"}
              </Button>
            </div>
          </form>
        </Modal>
      )}

      {withdrawTarget && (
        <Modal
          title={`Rút yêu cầu điều chỉnh · ${withdrawTarget.sku ?? withdrawTarget.productId.slice(0, 8)}`}
          onClose={() => {
            if (!withdrawSub.isBusy) setWithdrawTarget(null);
          }}
        >
          <form className="stack" onSubmit={handleConfirmWithdraw} noValidate>
            <RecoveryBanner
              state={withdrawSub.state}
              formError={withdrawErrorText}
              storageWarning={withdrawSub.storageWarning}
              refreshError={withdrawSub.refreshError}
              busy={withdrawSub.isBusy}
              onCheckStatus={() => void withdrawSub.checkStatus()}
              onRetryUnchanged={() =>
                void withdrawSub.retryUncertain((key, p) => {
                  const rec = p as { adjustmentId: string; withdrawReason: string };
                  return withdrawAdjustment(rec.adjustmentId, rec.withdrawReason, key);
                })
              }
              onRetryRefresh={() => setReloadTick((t) => t + 1)}
            />

            <p className="subtle">
              Sau khi rút yêu cầu, Chủ hộ sẽ không duyệt điều chỉnh này nữa và bạn có thể bấm{" "}
              <strong>Kiểm kê lại</strong> từ lịch sử điều chỉnh.
            </p>

            <div className="field">
              <label htmlFor="withdraw-reason-input">Lý do rút yêu cầu (bắt buộc)</label>
              <textarea
                id="withdraw-reason-input"
                rows={3}
                maxLength={500}
                disabled={withdrawSub.isBusy || withdrawSub.isLocked}
                value={withdrawReason}
                onChange={(e) => {
                  setWithdrawReason(e.target.value);
                  setWithdrawInputError("");
                  if (withdrawSub.canEdit) withdrawSub.markEdited();
                }}
                placeholder="Ví dụ: Đếm sót 1 hộp trên kệ cao"
              />
              {withdrawInputError && <span className="field-error">{withdrawInputError}</span>}
            </div>

            <div className="modal-actions">
              <Button
                type="button"
                variant="secondary"
                disabled={withdrawSub.isBusy}
                onClick={() => setWithdrawTarget(null)}
              >
                Quay lại
              </Button>
              <Button type="submit" disabled={withdrawSub.isBusy || withdrawSub.isLocked}>
                {withdrawSub.isBusy ? "Đang rút..." : "Xác nhận rút yêu cầu"}
              </Button>
            </div>
          </form>
        </Modal>
      )}
    </div>
  );
}
