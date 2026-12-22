"use client";
import { reservationLabel } from "@/features/inventory/voucher-helpers";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Badge, Button, EmptyState } from "@/components/ui";
import { lookupInventoryOperation } from "@/features/inventory/api";
import {
  listReconciliations,
  recheckReservation,
} from "@/features/inventory/reservation-api";
import { ApiError } from "@/lib/api-client";
import { PendingOperationsPanel } from "@/lib/pending-operations-panel";
import { RecoveryBanner } from "@/lib/recovery-banner";
import { inflightRecoveryStore, type ActiveRecoveryEntry } from "@/lib/submission-guard";
import { useOperationSubmission } from "@/lib/use-operation-recovery";
import type {
  RecheckResult,
  ReconciliationItemView,
  ReconciliationQueuePage,
} from "@/types/product-inventory";

function formatReconciliationOutcome(outcome: string | null): string {
  switch (outcome) {
    case "CLOSED_UNPAID":
      return "Đã khóa chưa thanh toán";
    case "PAID_CONFIRMED":
      return "Đã thanh toán";
    case "MISMATCH":
      return "Lệch dòng xuất bán";
    case "LATE_PAYMENT_ALERTED":
      return "Thu muộn sau nhả giữ";
    case "UNKNOWN":
      return "Chưa rõ kết quả";
    default:
      return outcome ? "Chưa rõ kết quả" : "Chờ đối soát";
  }
}

function ReconciliationRow({
  tenantId,
  userId,
  isOwner,
  item,
  onSuccessRefresh,
  onPendingChange,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  isOwner: boolean;
  item: ReconciliationItemView;
  onSuccessRefresh: () => Promise<void>;
  onPendingChange: () => void;
  onNotify: (msg: string) => void;
}) {
  const recheckSub = useOperationSubmission<RecheckResult>({
    tenantId,
    userId,
    operationType: "RECHECK_RESERVATION",
    resourceScopeId: `recheck-${item.reservationId}`,
    isAuthorized: isOwner,
    lookupFn: lookupInventoryOperation,
    onSuccess: async (res) => {
      onPendingChange();
      onNotify(`Đã đối soát đơn ${res.orderId}: ${formatReconciliationOutcome(res.outcome)}.`);
      await onSuccessRefresh();
    },
    onLookupSucceeded: async () => {
      onPendingChange();
      onNotify("Lệnh kiểm tra lại trước đó đã hoàn tất.");
      await onSuccessRefresh();
    },
    onRejected: async (err) => {
      onPendingChange();
      onNotify(err.message);
      await onSuccessRefresh();
    },
  });

  const eligibleToRecheck =
    item.canManualRecheck &&
    item.status === "ACTIVE" &&
    item.priceVerificationStatus === "VERIFIED";

  async function handleRecheck() {
    if (!eligibleToRecheck) {
      return;
    }
    const result = await recheckSub.submit(
      { reservationId: item.reservationId },
      `Kiểm tra lại giữ chỗ đơn ${item.orderId}`,
      (key) => recheckReservation(item.reservationId, key),
    );
    if (!result) {
      onPendingChange();
    }
  }

  return (
    <tr>
      <td>
        <code>{item.orderId}</code>
        <div className="subtle">{item.reservationId}</div>
      </td>
      <td>
        <Badge tone={item.status === "ACTIVE" ? "amber" : "gray"}>{reservationLabel(item.status)}</Badge>{" "}
        {item.priceVerificationStatus === "PENDING_POST_CHECK" && (
          <Badge tone="amber">Chờ P15</Badge>
        )}{" "}
        {item.reconciliationAlertedAt && <Badge tone="red">Đã cảnh báo R15</Badge>}
      </td>
      <td>{new Date(item.expiresAt).toLocaleString("vi-VN")}</td>
      <td>
        <div>Lần kiểm tra: {item.reconciliationAttempts}</div>
        <div className="subtle">
          {formatReconciliationOutcome(item.lastOutcome)}
          {item.lastDetail ? ` · ${item.lastDetail}` : ""}
        </div>
        {!eligibleToRecheck && item.status === "ACTIVE" && (
          <div className="subtle">
            {item.priceVerificationStatus === "PENDING_POST_CHECK"
              ? "Đang xác minh giá P15, chưa thể kiểm tra đóng thanh toán."
              : "Chưa đến hạn 10 phút, không thể giải phóng giữ chỗ trước hạn."}
          </div>
        )}
        {(recheckSub.isLocked || recheckSub.refreshError || recheckSub.storageWarning) && (
          <div style={{ marginTop: 8 }}>
            <RecoveryBanner
              state={recheckSub.state}
              storageWarning={recheckSub.storageWarning}
              refreshError={recheckSub.refreshError}
              busy={recheckSub.isBusy}
              onCheckStatus={() => void recheckSub.checkStatus()}
              onRetryUnchanged={() =>
                void recheckSub.retryUncertain((key) => recheckReservation(item.reservationId, key))
              }
              onVerifyReentered={() =>
                recheckSub.verifyMissingPayload({ reservationId: item.reservationId })
              }
              onRetryRefresh={() => void onSuccessRefresh()}
            />
          </div>
        )}
      </td>
      <td>
        <Button
          type="button"
          variant="secondary"
          disabled={!eligibleToRecheck || recheckSub.isBusy || recheckSub.isLocked}
          onClick={() => void handleRecheck()}
        >
          {recheckSub.isBusy ? "Đang kiểm tra..." : "Kiểm tra lại"}
        </Button>
      </td>
    </tr>
  );
}

/**
 * OWNER-only reservation reconciliation panel (R16, V3-03).
 * Uses idempotent RECHECK_RESERVATION operations so timeouts/reloads never record duplicate rechecks.
 */
export function ReconciliationPanel({
  tenantId,
  userId,
  isOwner,
  onChanged,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  isOwner: boolean;
  onChanged?: () => void;
  onNotify: (msg: string) => void;
}) {
  const [page, setPage] = useState(0);
  const [data, setData] = useState<ReconciliationQueuePage>({
    items: [],
    page: 0,
    size: 20,
    totalElements: 0,
    totalPages: 0,
  });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [pendingTick, setPendingTick] = useState(0);
  const seqRef = useRef(0);

  const loadQueue = useCallback(async () => {
    if (!isOwner) return;
    const seq = ++seqRef.current;
    setLoading(true);
    setError("");
    try {
      const res = await listReconciliations({ page, size: 20 });
      if (seq !== seqRef.current) return;
      setData(res);
    } catch (err) {
      if (seq !== seqRef.current) return;
      setError(
        err instanceof ApiError ? err.message : "Không tải được hàng đợi đối soát giữ hàng.",
      );
    } finally {
      if (seq === seqRef.current) {
        setLoading(false);
      }
    }
  }, [isOwner, page]);

  useEffect(() => {
    if (!isOwner) return;
    void Promise.resolve().then(() => loadQueue());
  }, [isOwner, loadQueue]);

  const pendingRechecks = useMemo<ActiveRecoveryEntry[]>(
    () => {
      void pendingTick;
      return inflightRecoveryStore
        .listActiveForUser(tenantId, userId)
        .filter((e) => e.ctx.operationType === "RECHECK_RESERVATION");
    },
    [tenantId, userId, pendingTick],
  );

  if (!isOwner) {
    return null;
  }

  async function refreshAll() {
    await loadQueue();
    onChanged?.();
  }

  return (
    <section className="panel" aria-label="Đơn giữ chỗ chờ đối soát">
      <div className="panel-toolbar wrap">
        <div>
          <h3 style={{ margin: 0 }}>Đơn giữ chỗ chờ đối soát (R16)</h3>
          <p className="subtle" style={{ margin: "4px 0 0" }}>
            Chỉ Chủ hộ xem danh sách quá hạn hoặc lệch dòng xuất bán và bấm Kiểm tra lại.
          </p>
        </div>
        <Button type="button" variant="secondary" onClick={() => void loadQueue()}>
          Làm mới đối soát
        </Button>
      </div>

      <div className="panel-body stack">
        <PendingOperationsPanel
          entries={pendingRechecks}
          permissions={[]}
          isOwner={isOwner}
          onEntriesChanged={() => setPendingTick((t) => t + 1)}
          onRefreshData={refreshAll}
          onNotify={onNotify}
        />

        {error ? (
          <p className="form-error" role="alert">
            {error}
          </p>
        ) : loading ? (
          <p className="muted">Đang tải danh sách giữ chỗ chờ đối soát...</p>
        ) : data.items.length === 0 ? (
          <EmptyState text="Không có đơn giữ chỗ nào đang chờ đối soát." />
        ) : (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Đơn hàng / Giữ chỗ</th>
                  <th>Trạng thái giữ</th>
                  <th>Hạn giữ</th>
                  <th>Số lần thử / Kết quả</th>
                  <th>Thao tác</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((item) => (
                  <ReconciliationRow
                    key={item.reservationId}
                    tenantId={tenantId}
                    userId={userId}
                    isOwner={isOwner}
                    item={item}
                    onSuccessRefresh={refreshAll}
                    onPendingChange={() => setPendingTick((t) => t + 1)}
                    onNotify={onNotify}
                  />
                ))}
              </tbody>
            </table>
          </div>
        )}

        {data.totalPages > 1 && (
          <div className="pagination">
            <span>
              Trang {data.page + 1} / {data.totalPages}
            </span>
            <div className="row">
              <Button
                variant="secondary"
                disabled={page <= 0}
                onClick={() => setPage((p) => Math.max(0, p - 1))}
              >
                Trước
              </Button>
              <Button
                variant="secondary"
                disabled={page + 1 >= data.totalPages}
                onClick={() => setPage((p) => p + 1)}
              >
                Sau
              </Button>
            </div>
          </div>
        )}
      </div>
    </section>
  );
}
