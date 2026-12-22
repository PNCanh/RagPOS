"use client";
import { referenceLabel } from "@/features/inventory/voucher-helpers";
import { useCallback, useEffect, useRef, useState } from "react";
import { Badge, Button, Modal } from "@/components/ui";
import { acknowledgeOwnerAlert, pollOwnerAlerts } from "@/features/inventory/api";
import { parseAlertSummary } from "@/features/inventory/voucher-helpers";
import type { AlertView } from "@/types/product-inventory";

const ALERT_TYPE_LABELS: Record<string, string> = {
  DAMAGE_LOSS_STOCK_OUT: "Xuất hủy / Hư hỏng / Mất mát",
  RECONCILIATION_OVERDUE: "Đối soát tồn kho quá hạn",
  LATE_PAYMENT_AFTER_RELEASE: "Thanh toán muộn sau nhả giữ chỗ",
  RETURN_DAMAGED: "Hàng trả về hư hỏng",
  RETURN_DISCREPANCY: "Chênh lệch nhận hàng trả",
};

const ALERT_PAGE_SIZE = 20;

function mergeUniqueAlerts(existing: AlertView[], incoming: AlertView[]): AlertView[] {
  const seen = new Set<string>();
  const merged: AlertView[] = [];
  for (const item of [...existing, ...incoming]) {
    if (!seen.has(item.alertId)) {
      seen.add(item.alertId);
      merged.push(item);
    }
  }
  return merged;
}

/**
 * Owner-only durable alerts bar (XN-DESIGN-01, D6-08):
 * - Polls every 15s when OWNER is online (unacknowledgedOnly=true).
 * - Reloads loaded page range [0..loadedPage] consistently when acknowledging or polling so page shifts never drop alerts.
 * - Guards against out-of-order async responses & account switches via sequence/generation tokens.
 * - NEVER auto-marks read on poll and NEVER triggers balance table reloads.
 */
export function OwnerAlertsBar({
  isOwner,
  sessionKey = "default",
  onNotify,
}: {
  isOwner: boolean;
  sessionKey?: string;
  onNotify: (msg: string) => void;
}) {
  const [alerts, setAlerts] = useState<AlertView[]>([]);
  const [unackCount, setUnackCount] = useState(0);
  const [totalElements, setTotalElements] = useState(0);
  const [loadedPage, setLoadedPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loadingMore, setLoadingMore] = useState(false);
  const [openModal, setOpenModal] = useState(false);
  const [ackBusyId, setAckBusyId] = useState<string | null>(null);
  const currentSessionSig = `${isOwner}|${sessionKey}`;
  const [prevSessionSig, setPrevSessionSig] = useState(currentSessionSig);

  if (prevSessionSig !== currentSessionSig) {
    setPrevSessionSig(currentSessionSig);
    setAlerts([]);
    setUnackCount(0);
    setTotalElements(0);
    setLoadedPage(0);
    setTotalPages(0);
    setOpenModal(false);
    setAckBusyId(null);
  }

  const loadedPageRef = useRef(0);
  const genRef = useRef(0);
  const reqSeqRef = useRef(0);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      genRef.current += 1;
    };
  }, []);

  const fetchPagesThrough = useCallback(
    async (maxPage: number) => {
      if (!isOwner) return;
      const gen = genRef.current;
      const seq = ++reqSeqRef.current;
      const clampedTarget = Math.max(0, maxPage);

      const firstRes = await pollOwnerAlerts({
        unacknowledgedOnly: true,
        page: 0,
        size: ALERT_PAGE_SIZE,
      });
      if (!mountedRef.current || genRef.current !== gen || reqSeqRef.current !== seq) {
        return;
      }

      const maxAvailablePage = Math.max(0, firstRes.totalPages - 1);
      const effectiveMaxPage = Math.min(clampedTarget, maxAvailablePage);
      let combined = [...firstRes.items];
      let finalMeta = firstRes;

      if (effectiveMaxPage > 0) {
        const restPages = await Promise.all(
          Array.from({ length: effectiveMaxPage }, (_, idx) =>
            pollOwnerAlerts({
              unacknowledgedOnly: true,
              page: idx + 1,
              size: ALERT_PAGE_SIZE,
            }),
          ),
        );
        if (!mountedRef.current || genRef.current !== gen || reqSeqRef.current !== seq) {
          return;
        }
        for (const p of restPages) {
          combined = mergeUniqueAlerts(combined, p.items);
          finalMeta = p;
        }
      }

      loadedPageRef.current = effectiveMaxPage;
      setAlerts(combined);
      setLoadedPage(effectiveMaxPage);
      setUnackCount(finalMeta.unacknowledgedCount);
      setTotalElements(finalMeta.totalElements);
      setTotalPages(finalMeta.totalPages);
    },
    [isOwner],
  );

  useEffect(() => {
    genRef.current += 1;
    reqSeqRef.current += 1;
    loadedPageRef.current = 0;

    if (!isOwner) return;

    const pollNow = () => {
      if (typeof navigator !== "undefined" && !navigator.onLine) return;
      void fetchPagesThrough(loadedPageRef.current).catch(() => {
        // Transient polling errors do not disrupt inventory workflow
      });
    };

    pollNow();
    const timer = setInterval(pollNow, 15_000);
    if (typeof window !== "undefined") {
      window.addEventListener("online", pollNow);
    }
    return () => {
      genRef.current += 1;
      clearInterval(timer);
      if (typeof window !== "undefined") {
        window.removeEventListener("online", pollNow);
      }
    };
  }, [isOwner, sessionKey, fetchPagesThrough]);

  async function handleLoadMore() {
    if (loadingMore || loadedPage + 1 >= totalPages) return;
    const nextPage = loadedPage + 1;
    setLoadingMore(true);
    try {
      await fetchPagesThrough(nextPage);
    } catch (err) {
      onNotify(err instanceof Error ? err.message : "Không tải thêm được cảnh báo.");
    } finally {
      if (mountedRef.current) {
        setLoadingMore(false);
      }
    }
  }

  async function handleAcknowledge(alertId: string) {
    if (ackBusyId) return;
    const gen = genRef.current;
    setAckBusyId(alertId);
    try {
      await acknowledgeOwnerAlert(alertId);
      if (!mountedRef.current || genRef.current !== gen) return;
      onNotify("Đã xác nhận cảnh báo kho.");
      await fetchPagesThrough(loadedPageRef.current);
    } catch (err) {
      if (mountedRef.current && genRef.current === gen) {
        onNotify(err instanceof Error ? err.message : "Không thể xác nhận cảnh báo.");
      }
    } finally {
      if (mountedRef.current) {
        setAckBusyId(null);
      }
    }
  }

  if (!isOwner || unackCount === 0) {
    return null;
  }

  const latest = alerts[0];
  const hasMorePages = loadedPage + 1 < totalPages;

  return (
    <>
      <section
        className="panel"
        aria-label="Cảnh báo Chủ hộ"
        style={{ borderColor: "#f59e0b", background: "#fffbeb" }}
      >
        <div className="panel-body row between wrap" style={{ padding: "14px 20px", gap: 12 }}>
          <div className="row wrap" style={{ gap: 10, minWidth: 0 }}>
            <Badge tone="amber">{unackCount} cảnh báo chưa xác nhận</Badge>
            {latest && (
              <span>
                <strong>{ALERT_TYPE_LABELS[latest.alertType] || latest.title}</strong> ·{" "}
                <span className="muted">
                  {new Date(latest.createdAt).toLocaleString("vi-VN")}
                </span>
              </span>
            )}
          </div>
          <div className="row wrap" style={{ gap: 8 }}>
            {latest && (
              <Button
                variant="secondary"
                disabled={ackBusyId === latest.alertId}
                onClick={() => void handleAcknowledge(latest.alertId)}
              >
                {ackBusyId === latest.alertId ? "Đang xác nhận..." : "Xác nhận mới nhất"}
              </Button>
            )}
            <Button onClick={() => setOpenModal(true)}>Xem tất cả cảnh báo</Button>
          </div>
        </div>
      </section>

      {openModal && (
        <Modal title="Cảnh báo kho dành cho Chủ hộ" onClose={() => setOpenModal(false)} wide>
          <div className="stack">
            {alerts.map((al) => {
              const summary = parseAlertSummary(al.summaryPayloadJson);
              return (
                <div className="history-entry" key={al.alertId}>
                  <div className="row between wrap">
                    <div>
                      <Badge tone={al.alertType === "LATE_PAYMENT_AFTER_RELEASE" ? "red" : "amber"}>
                        {ALERT_TYPE_LABELS[al.alertType] || "Cảnh báo kho"}
                      </Badge>{" "}
                      <strong style={{ marginLeft: 8 }}>{al.title}</strong>
                    </div>
                    <span className="subtle">
                      {new Date(al.createdAt).toLocaleString("vi-VN")}
                    </span>
                  </div>
                  <p className="subtle" style={{ marginTop: 6 }}>
                    Tham chiếu: {referenceLabel(al.referenceType)} · {al.referenceId}
                  </p>
                  {al.summaryPayloadJson && (
                    <p className="subtle" style={{ marginTop: 4 }}>
                      Chi tiết: {summary.humanText}
                    </p>
                  )}
                  <div className="row" style={{ justifyContent: "flex-end", marginTop: 10 }}>
                    <Button
                      variant="secondary"
                      disabled={ackBusyId === al.alertId}
                      onClick={() => void handleAcknowledge(al.alertId)}
                    >
                      {ackBusyId === al.alertId ? "Đang xác nhận..." : "Xác nhận đã xem"}
                    </Button>
                  </div>
                </div>
              );
            })}
            {hasMorePages && (
              <Button
                variant="secondary"
                disabled={loadingMore}
                onClick={() => void handleLoadMore()}
              >
                {loadingMore
                  ? "Đang tải thêm..."
                  : `Tải thêm (${alerts.length}/${totalElements})`}
              </Button>
            )}
          </div>
        </Modal>
      )}
    </>
  );
}
