"use client";
import { unitLabel } from "@/features/products/validation";
import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from "react";
import {
  Badge,
  Button,
  EmptyState,
  Field,
  Modal,
  PageHeading,
  SearchInput,
} from "@/components/ui";
import { PendingOperationsPanel } from "@/lib/pending-operations-panel";
import { RecoveryBanner } from "@/lib/recovery-banner";
import { inflightRecoveryStore, type ActiveRecoveryEntry } from "@/lib/submission-guard";
import { useOperationSubmission } from "@/lib/use-operation-recovery";
import {
  compensateTransaction,
  getBalanceDetail,
  getLedgerTransactionDetail,
  listBalances,
  lookupInventoryOperation,
  searchStockLedger,
} from "@/features/inventory/api";
import { searchReservationHistory } from "@/features/inventory/reservation-api";
import {
  referenceLabel,
  reasonLabel,
  canShowCompensateAction,
  validateCompensationForm,
} from "@/features/inventory/voucher-helpers";
import type {
  CompensateResult,
  InventoryBalanceView,
  LedgerEntryView,
  PagedLedgerView,
  ReservationHistoryAction,
  ReservationHistoryPage,
} from "@/types/product-inventory";

const MOVEMENT_LABELS: Record<string, string> = {
  STOCK_IN: "Nhập kho",
  STOCK_OUT: "Xuất kho",
  SALE_OUT: "Xuất bán",
  RETURN_IN: "Nhận trả hàng",
  ADJUSTMENT: "Điều chỉnh kiểm kê",
};

const RESERVATION_ACTION_LABELS: Record<ReservationHistoryAction, string> = {
  RESERVE: "Giữ hàng",
  RELEASE: "Giải phóng giữ",
  COMMIT: "Xuất bán trừ giữ",
  EXPIRE: "Hết hạn giữ",
  RECONCILE: "Đối soát",
};

const COMPENSATE_REASON_CODES = [
  { code: "QTY_TYPO", label: "Nhập sai số lượng" },
  { code: "WRONG_VOUCHER_LINE", label: "Nhầm mặt hàng trên phiếu" },
  { code: "CORRECTION", label: "Hiệu chỉnh số liệu nhập/xuất" },
  { code: "OTHER", label: "Lý do khác" },
];

function serviceLabel(source: string) {
  const names: Record<string, string> = {
    "order-service": "Bán hàng", "inventory-service": "Kho", "product-service": "Sản phẩm",
    "payment-service": "Thanh toán",
  };
  return names[source] ?? "Hệ thống";
}

function historyReason(reason: string) {
  if (reason === "OTHER: Order cancelled after payment was closed") return "Đã đóng thanh toán và nhả giữ";
  return reason.replace(/^(CUSTOMER_CHANGED_MIND|OTHER): /, "");
}

const UUID_REGEX =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function roundByScale(value: number, scale: number): number {
  const factor = Math.pow(10, Math.max(0, scale));
  return Math.round(value * factor) / factor;
}

export function StockLedgerTab({
  receiptHistory,
  tenantId,
  userId,
  isOwner,
  initialProductId,
  onClearProductFilter,
  onNotify,
}: {
  receiptHistory?: React.ReactNode;
  tenantId: string;
  userId: string;
  isOwner: boolean;
  initialProductId?: string;
  onClearProductFilter: () => void;
  onNotify: (msg: string) => void;
}) {
  const [page, setPage] = useState(0);
  const [prevInitialProductId, setPrevInitialProductId] = useState(initialProductId);
  const [selectedProductId, setSelectedProductId] = useState(initialProductId || "");
  if (prevInitialProductId !== initialProductId) {
    setPrevInitialProductId(initialProductId);
    setSelectedProductId(initialProductId || "");
    setPage(0);
  }
  const [productSearchText, setProductSearchText] = useState("");
  const [productPickerResults, setProductPickerResults] = useState<InventoryBalanceView[]>([]);
  const [searchingProduct, setSearchingProduct] = useState(false);

  const [showReceipts,setShowReceipts]=useState(false);
  const [activeSubTab, setActiveSubTab] = useState<"ledger" | "reservations">("ledger");
  const [voucherCode, setVoucherCode] = useState("");
  const [movementType, setMovementType] = useState("");
  const [reservationAction, setReservationAction] = useState<ReservationHistoryAction | "">("");
  const [fromDate, setFromDate] = useState("");
  const [toDate, setToDate] = useState("");
  const [actorFilter, setActorFilter] = useState("");
  const [orderFilter, setOrderFilter] = useState("");

  const [result, setResult] = useState<PagedLedgerView>({
    items: [],
    page: 0,
    size: 20,
    totalElements: 0,
    totalPages: 0,
  });
  const [resHistory, setResHistory] = useState<ReservationHistoryPage>({
    items: [],
    page: 0,
    size: 20,
    totalElements: 0,
    totalPages: 0,
  });
  const [loading, setLoading] = useState(true);
  const [resLoading, setResLoading] = useState(false);
  const [error, setError] = useState("");
  const [resError, setResError] = useState("");

  const [detailEntry, setDetailEntry] = useState<LedgerEntryView | null>(null);
  const [detailBusy, setDetailBusy] = useState(false);

  const [compensateTarget, setCompensateTarget] = useState<LedgerEntryView | null>(null);
  const [compStep, setCompStep] = useState<"input" | "preview" | "result">("input");
  const [compQty, setCompQty] = useState("");
  const [compReasonCode, setCompReasonCode] = useState("");
  const [compReasonDetail, setCompReasonDetail] = useState("");
  const [compValidationError, setCompValidationError] = useState("");
  const [compLiveBalance, setCompLiveBalance] = useState<InventoryBalanceView | null>(null);
  const [compBalanceLoading, setCompBalanceLoading] = useState(false);
  const [compBalanceError, setCompBalanceError] = useState("");
  const [completedCompensate, setCompletedCompensate] = useState<CompensateResult | null>(null);
  const compPreviewGenRef = useRef(0);

  const [reloadTick, setReloadTick] = useState(0);
  const [pendingCompTick, setPendingCompTick] = useState(0);

  const loadLedger = useCallback(() => {
    setPendingCompTick((t) => t + 1);
    setReloadTick((t) => t + 1);
  }, []);

  const refreshLedgerAsync = useCallback(async () => {
    const trimmedActorLocal = actorFilter.trim();
    const trimmedOrderLocal = orderFilter.trim();
    const fromIso = fromDate ? `${fromDate}T00:00:00Z` : undefined;
    const toIso = toDate ? `${toDate}T23:59:59Z` : undefined;
    const res = await searchStockLedger({
      productId: selectedProductId || undefined,
      voucherCode: voucherCode.trim() || undefined,
      movementType: movementType || undefined,
      actorUserId: trimmedActorLocal || undefined,
      orderId: trimmedOrderLocal || undefined,
      from: fromIso,
      to: toIso,
      page,
      size: 20,
    });
    setResult(res);
    setError("");
  }, [actorFilter, fromDate, movementType, orderFilter, page, selectedProductId, toDate, voucherCode]);

  const pendingCompOps: ActiveRecoveryEntry[] = useMemo(() => {
    void compensateTarget;
    void reloadTick;
    void pendingCompTick;
    return inflightRecoveryStore
      .listActiveForUser(tenantId, userId)
      .filter((e) => e.ctx.operationType === "COMPENSATE_STOCK");
  }, [tenantId, userId, compensateTarget, reloadTick, pendingCompTick]);

  const compSub = useOperationSubmission<CompensateResult>({
    tenantId,
    userId,
    operationType: "COMPENSATE_STOCK",
    resourceScopeId: compensateTarget ? `comp-${compensateTarget.transactionId}` : null,
    isAuthorized: isOwner,
    lookupFn: lookupInventoryOperation,
    onSuccess: async (res) => {
      onNotify(
        `Đã bù giao dịch (${res.deltaQuantity > 0 ? `+${res.deltaQuantity}` : res.deltaQuantity}): S ${res.beforeOnHand} → ${res.afterOnHand}.`,
      );
      setCompletedCompensate(res);
      setCompStep("result");
      loadLedger();
    },
    onLookupSucceeded: async () => {
      onNotify("Giao dịch bù trước đó đã được xác nhận hoàn tất.");
      setCompensateTarget(null);
      setCompletedCompensate(null);
      setCompStep("input");
      loadLedger();
    },
  });

  const trimmedActor = actorFilter.trim();
  const trimmedOrder = orderFilter.trim();
  const filterValidationError =
    fromDate && toDate && fromDate > toDate
      ? "Ngày bắt đầu không được lớn hơn ngày kết thúc."
      : trimmedActor && !UUID_REGEX.test(trimmedActor)
        ? "Mã người thao tác (UUID) chưa đúng định dạng."
        : trimmedOrder && !UUID_REGEX.test(trimmedOrder)
          ? "Mã đơn hàng (UUID) chưa đúng định dạng."
          : "";

  useEffect(() => {
    if (filterValidationError) {
      return;
    }
    let active = true;
    const fromIso = fromDate ? `${fromDate}T00:00:00Z` : undefined;
    const toIso = toDate ? `${toDate}T23:59:59Z` : undefined;

    if (activeSubTab === "reservations") {
      void Promise.resolve().then(() => {
        if (!active) return;
        setResLoading(true);
        searchReservationHistory({
          productId: selectedProductId || undefined,
          orderId: trimmedOrder || undefined,
          action: reservationAction || undefined,
          from: fromIso,
          to: toIso,
          page,
          size: 20,
        })
          .then((res) => {
            if (!active) return;
            setResHistory(res);
            setResError("");
          })
          .catch((err) => {
            if (!active) return;
            setResError(
              err instanceof Error ? err.message : "Không tải được lịch sử giữ hàng (R).",
            );
          })
          .finally(() => {
            if (active) setResLoading(false);
          });
      });
      return () => {
        active = false;
      };
    }

    searchStockLedger({
      productId: selectedProductId || undefined,
      voucherCode: voucherCode.trim() || undefined,
      movementType: movementType || undefined,
      actorUserId: trimmedActor || undefined,
      orderId: trimmedOrder || undefined,
      from: fromIso,
      to: toIso,
      page,
      size: 20,
    })
      .then((res) => {
        if (!active) return;
        setResult(res);
        setError("");
      })
      .catch((err) => {
        if (!active) return;
        setError(err instanceof Error ? err.message : "Không tải được sổ biến động kho.");
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [
    activeSubTab,
    filterValidationError,
    selectedProductId,
    voucherCode,
    movementType,
    reservationAction,
    trimmedActor,
    trimmedOrder,
    fromDate,
    toDate,
    page,
    reloadTick,
  ]);

  async function handleProductFilterSearch() {
    if (!productSearchText.trim()) {
      setProductPickerResults([]);
      return;
    }
    setSearchingProduct(true);
    try {
      // D6-07: Query Inventory Service directly (inventory.read) instead of Product Service (/api/products)
      const res = await listBalances({
        q: productSearchText.trim(),
        includeZeroDiscontinued: true,
        page: 0,
        size: 10,
      });
      setProductPickerResults(res.items);
    } catch (err) {
      onNotify(err instanceof Error ? err.message : "Không tìm được sản phẩm trong kho.");
    } finally {
      setSearchingProduct(false);
    }
  }

  function resetAllFilters() {
    setSelectedProductId("");
    setProductSearchText("");
    setProductPickerResults([]);
    setVoucherCode("");
    setMovementType("");
    setReservationAction("");
    setFromDate("");
    setToDate("");
    setActorFilter("");
    setOrderFilter("");
    setPage(0);
    setError("");
    setResError("");
    onClearProductFilter();
  }

  async function openDetailById(transactionId: string) {
    if (detailBusy) return;
    setDetailBusy(true);
    try {
      const entry = await getLedgerTransactionDetail(transactionId);
      setDetailEntry(entry);
    } catch (err) {
      onNotify(err instanceof Error ? err.message : "Không tải được chi tiết giao dịch.");
    } finally {
      setDetailBusy(false);
    }
  }

  function openCompensate(entry: LedgerEntryView) {
    compPreviewGenRef.current += 1;
    setCompensateTarget(entry);
    setCompStep("input");
    setCompletedCompensate(null);
    setCompLiveBalance(null);
    setCompBalanceLoading(false);
    setCompBalanceError("");
    setCompQty(String(Math.abs(entry.deltaQuantity)));
    setCompReasonCode("");
    setCompReasonDetail("");
    setCompValidationError("");
  }

  async function refreshCompLiveBalance(productId: string) {
    const gen = ++compPreviewGenRef.current;
    setCompBalanceLoading(true);
    setCompBalanceError("");
    try {
      const bal = await getBalanceDetail(productId);
      if (compPreviewGenRef.current !== gen) return;
      setCompLiveBalance(bal);
    } catch (err) {
      if (compPreviewGenRef.current !== gen) return;
      setCompLiveBalance(null);
      setCompBalanceError(
        err instanceof Error
          ? err.message
          : "Không tải được số dư tồn kho hiện tại để xem trước bù.",
      );
    } finally {
      if (compPreviewGenRef.current === gen) {
        setCompBalanceLoading(false);
      }
    }
  }

  function handleMoveToCompPreview(event: FormEvent) {
    event.preventDefault();
    if (!compensateTarget || !isOwner || !compSub.canEdit) return;
    const check = validateCompensationForm({
      quantityText: compQty,
      maxQuantity: Math.abs(compensateTarget.deltaQuantity),
      quantityScale: compensateTarget.quantityScale,
      reasonCode: compReasonCode,
      reasonDetail: compReasonDetail,
    });
    if (check.error || check.quantity == null || !check.reasonCode || !check.reasonDetail) {
      setCompValidationError(check.error ?? "Thông tin bù giao dịch chưa hợp lệ.");
      return;
    }
    setCompValidationError("");
    setCompStep("preview");
    void refreshCompLiveBalance(compensateTarget.productId);
  }

  async function executeCompensateCall(requestKey: string, canonicalPayload: unknown): Promise<CompensateResult> {
    if (!compensateTarget) {
      throw new Error("Thiếu giao dịch gốc để bù.");
    }
    return compensateTransaction(
      compensateTarget.transactionId,
      canonicalPayload as { quantity: number; reasonCode: string; reasonDetail: string },
      requestKey,
    );
  }

  async function handleConfirmCompensate() {
    if (!compensateTarget || !isOwner || compSub.isLocked) return;
    const check = validateCompensationForm({
      quantityText: compQty,
      maxQuantity: Math.abs(compensateTarget.deltaQuantity),
      quantityScale: compensateTarget.quantityScale,
      reasonCode: compReasonCode,
      reasonDetail: compReasonDetail,
    });
    if (check.error || check.quantity == null || !check.reasonCode || !check.reasonDetail) {
      setCompValidationError(check.error ?? "Thông tin bù giao dịch chưa hợp lệ.");
      setCompStep("input");
      return;
    }

    const payload = {
      quantity: check.quantity,
      reasonCode: check.reasonCode,
      reasonDetail: check.reasonDetail,
    };
    setCompValidationError("");
    await compSub.submit(
      payload,
      `Bù ${compensateTarget.voucherCode || compensateTarget.sku}`,
      executeCompensateCall,
    );
  }

  const parsedCompQty = Number(compQty);
  const compProjectedDelta =
    compensateTarget && Number.isFinite(parsedCompQty)
      ? compensateTarget.deltaQuantity > 0
        ? -parsedCompQty
        : parsedCompQty
      : 0;

  if(showReceipts && receiptHistory) return <div className="stack">
    <Button type="button" variant="secondary" onClick={()=>setShowReceipts(false)}>Quay lại sổ biến động</Button>
    {receiptHistory}
  </div>;
  return (
    <div className="stack">
      <PageHeading
        title="Sổ biến động tồn kho (K18)"
        description="Lịch sử biến động tồn kho bất biến (append-only). Chủ hộ có thể tạo giao dịch bù duy nhất cho phiếu nhập/xuất thủ công sai."
        actions={
          <Button variant="secondary" onClick={resetAllFilters}>
            Xóa bộ lọc
          </Button>
        }
      />

      <PendingOperationsPanel
        entries={pendingCompOps}
        permissions={[]}
        isOwner={isOwner}
        onEntriesChanged={() => setPendingCompTick((t) => t + 1)}
        onRefreshData={refreshLedgerAsync}
        onNotify={onNotify}
      />

      <section className="panel">
        <div
          className="panel-body row"
          role="tablist"
          aria-label="Chế độ xem sổ kho"
          style={{ gap: 8, paddingBottom: 0 }}
        >
          <Button
            type="button"
            role="tab"
            aria-selected={activeSubTab === "ledger"}
            variant={activeSubTab === "ledger" ? "primary" : "secondary"}
            onClick={() => {
              setActiveSubTab("ledger");
              setPage(0);
            }}
          >
            Biến động tồn kho
          </Button>
          <Button
            type="button"
            role="tab"
            aria-selected={activeSubTab === "reservations"}
            variant={activeSubTab === "reservations" ? "primary" : "secondary"}
            onClick={() => {
              setActiveSubTab("reservations");
              setPage(0);
            }}
          >
            Lịch sử giữ hàng
          </Button>
          {receiptHistory && <Button type="button" role="tab" aria-selected={false} variant="secondary"
            onClick={()=>setShowReceipts(true)}>Phiếu nhận trả (gồm hàng hỏng)</Button>}
        </div>
        <div className="panel-toolbar wrap">
          {activeSubTab === "ledger" && (
            <SearchInput
              value={voucherCode}
              onChange={(val) => {
                setPage(0);
                setVoucherCode(val);
              }}
              placeholder="Tìm theo mã phiếu (ví dụ: PK-IN-000001)..."
            />
          )}
          <div className="row" style={{ gap: 6 }}>
            <input
              aria-label="Tìm sản phẩm để lọc sổ kho"
              value={productSearchText}
              onChange={(e) => setProductSearchText(e.target.value)}
              placeholder="Tên hoặc SKU sản phẩm..."
              style={{
                border: "1px solid var(--line)",
                borderRadius: 8,
                padding: "8px 12px",
                minHeight: 40,
              }}
            />
            <Button
              type="button"
              variant="secondary"
              disabled={searchingProduct}
              onClick={() => void handleProductFilterSearch()}
            >
              {searchingProduct ? "Đang tìm..." : "Lọc SP"}
            </Button>
            {selectedProductId && (
              <Button
                type="button"
                variant="secondary"
                onClick={() => {
                  setSelectedProductId("");
                  onClearProductFilter();
                }}
              >
                Bỏ lọc SP
              </Button>
            )}
          </div>
          {activeSubTab === "ledger" ? (
            <select
              aria-label="Lọc loại biến động"
              value={movementType}
              onChange={(e) => {
                setPage(0);
                setMovementType(e.target.value);
              }}
            >
              <option value="">Tất cả loại biến động</option>
              {Object.entries(MOVEMENT_LABELS).map(([k, label]) => (
                <option key={k} value={k}>
                  {label}
                </option>
              ))}
            </select>
          ) : (
            <select
              aria-label="Lọc thao tác giữ hàng"
              value={reservationAction}
              onChange={(e) => {
                setPage(0);
                setReservationAction(e.target.value as ReservationHistoryAction | "");
              }}
            >
              <option value="">Tất cả thao tác giữ hàng</option>
              {Object.entries(RESERVATION_ACTION_LABELS).map(([k, label]) => (
                <option key={k} value={k}>
                  {label}
                </option>
              ))}
            </select>
          )}
          <input
            type="date"
            aria-label="Từ ngày"
            value={fromDate}
            onChange={(e) => {
              setPage(0);
              const nextFrom = e.target.value;
              setFromDate(nextFrom);
              if (toDate && nextFrom > toDate) {
                setError("Ngày bắt đầu không được lớn hơn ngày kết thúc.");
              } else {
                setError("");
              }
            }}
          />
          <input
            type="date"
            aria-label="Đến ngày"
            value={toDate}
            onChange={(e) => {
              setPage(0);
              const nextTo = e.target.value;
              setToDate(nextTo);
              if (fromDate && nextTo && fromDate > nextTo) {
                setError("Ngày kết thúc phải lớn hơn hoặc bằng ngày bắt đầu.");
              } else {
                setError("");
              }
            }}
          />
          <input
            aria-label="Lọc theo người thao tác (UUID)"
            value={actorFilter}
            onChange={(e) => {
              setPage(0);
              setActorFilter(e.target.value);
            }}
            placeholder="UUID người thao tác..."
            style={{
              border: "1px solid var(--line)",
              borderRadius: 8,
              padding: "8px 10px",
              minHeight: 40,
            }}
          />
          <input
            aria-label="Lọc theo mã đơn (UUID)"
            value={orderFilter}
            onChange={(e) => {
              setPage(0);
              setOrderFilter(e.target.value);
            }}
            placeholder="UUID đơn hàng..."
            style={{
              border: "1px solid var(--line)",
              borderRadius: 8,
              padding: "8px 10px",
              minHeight: 40,
            }}
          />
          <Button variant="secondary" onClick={() => void loadLedger()}>
            Làm mới
          </Button>
        </div>

        {productPickerResults.length > 0 && (
          <div className="panel-body" style={{ paddingTop: 0 }}>
            <div className="product-picker-list" style={{ maxHeight: 140 }}>
              {productPickerResults.map((p) => (
                <button
                  type="button"
                  key={p.productId}
                  onClick={() => {
                    setSelectedProductId(p.productId);
                    setProductSearchText(`${p.sku} · ${p.productName}`);
                    setProductPickerResults([]);
                    setPage(0);
                  }}
                >
                  <span>
                    <strong>{p.sku}</strong> · {p.productName}
                  </span>
                  <span className="subtle">{unitLabel(p.unitCode)}</span>
                </button>
              ))}
            </div>
          </div>
        )}

        {filterValidationError || (activeSubTab === "reservations" ? resError : error) ? (
          <div className="panel-body row between wrap" style={{ gap: 8 }}>
            <p className="form-error" role="alert" style={{ margin: 0 }}>
              {filterValidationError || (activeSubTab === "reservations" ? resError : error)}
            </p>
            <Button variant="secondary" onClick={() => void loadLedger()}>
              Thử lại
            </Button>
          </div>
        ) : activeSubTab === "reservations" ? (
          resLoading ? (
            <div className="panel-body muted">Đang tải lịch sử giữ hàng (R)...</div>
          ) : resHistory.items.length === 0 ? (
            <EmptyState text="Chưa có biến động giữ hàng nào phù hợp." />
          ) : (
            <div className="table-scroll">
              <table>
                <thead>
                  <tr>
                    <th>Thời gian</th>
                    <th>Thao tác</th>
                    <th>Sản phẩm</th>
                    <th>Thay đổi (R)</th>
                    <th>Trước → Sau (R)</th>
                    <th>Mã đơn (orderId)</th>
                    <th>Nguồn / Lý do</th>
                  </tr>
                </thead>
                <tbody>
                  {resHistory.items.map((row) => (
                    <tr key={row.historyId}>
                      <td className="subtle">
                        {new Date(row.occurredAt).toLocaleString("vi-VN")}
                      </td>
                      <td>
                        <Badge
                          tone={
                            row.action === "RESERVE"
                              ? "amber"
                              : row.action === "COMMIT"
                                ? "blue"
                                : "gray"
                          }
                        >
                          {RESERVATION_ACTION_LABELS[row.action] || "Thao tác khác"}
                        </Badge>
                      </td>
                      <td>
                        <strong>{row.sku || row.productId}</strong>
                        <br />
                        <span className="subtle">{row.productName || "—"}</span>
                      </td>
                      <td>
                        <strong
                          style={{
                            color: row.quantityDelta >= 0 ? "#b45309" : "#15803d",
                          }}
                        >
                          {row.quantityDelta > 0
                            ? `+${row.quantityDelta}`
                            : row.quantityDelta}{" "}
                          {unitLabel(row.unitCode)}
                        </strong>
                      </td>
                      <td>
                        {row.reservedBefore} → <strong>{row.reservedAfter}</strong>{" "}
                        {unitLabel(row.unitCode)}
                      </td>
                      <td>
                        <code>{row.orderId}</code>
                      </td>
                      <td>
                        <span>{row.sourceService ? serviceLabel(row.sourceService) : "—"}</span>
                        {row.reason && (
                          <>
                            <br />
                            <span className="subtle">{historyReason(row.reason)}</span>
                          </>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )
        ) : loading ? (
          <div className="panel-body muted">Đang tải sổ biến động kho...</div>
        ) : result.items.length === 0 ? (
          <EmptyState text="Chưa có giao dịch biến động kho nào phù hợp." />
        ) : (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Thời gian</th>
                  <th>Mã phiếu / Loại</th>
                  <th>Sản phẩm</th>
                  <th>Thay đổi</th>
                  <th>Trước → Sau (S)</th>
                  <th>Lý do</th>
                  <th>Liên kết / Thao tác</th>
                </tr>
              </thead>
              <tbody>
                {result.items.map((row) => (
                  <tr key={row.transactionId}>
                    <td className="subtle">
                      {new Date(row.createdAt).toLocaleString("vi-VN")}
                    </td>
                    <td>
                      <strong>{row.voucherCode || referenceLabel(row.referenceType)}</strong>
                      <br />
                      <Badge tone={row.isInitialStock ? "blue" : "gray"}>
                        {row.isInitialStock
                          ? "Tồn ban đầu"
                          : MOVEMENT_LABELS[row.movementType] || "Biến động khác"}
                      </Badge>
                    </td>
                    <td>
                      <strong>{row.sku || row.productId}</strong>
                      <br />
                      <span className="subtle">{row.productName || "—"}</span>
                    </td>
                    <td>
                      <strong
                        style={{
                          color: row.deltaQuantity >= 0 ? "#15803d" : "#dc2626",
                        }}
                      >
                        {row.deltaQuantity > 0 ? `+${row.deltaQuantity}` : row.deltaQuantity}{" "}
                        {unitLabel(row.unitCode)}
                      </strong>
                    </td>
                    <td>
                      {row.beforeOnHand} → <strong>{row.afterOnHand}</strong> {unitLabel(row.unitCode)}
                    </td>
                    <td>
                      <span>{reasonLabel(row.reasonCode)}</span>
                      {row.reasonDetail && (
                        <>
                          <br />
                          <span className="subtle">{row.reasonDetail}</span>
                        </>
                      )}
                    </td>
                    <td>
                      <div className="table-actions">
                        <button
                          type="button"
                          onClick={() => setDetailEntry(row)}
                        >
                          Chi tiết
                        </button>
                        {row.compensatesTransactionId && (
                          <button
                            type="button"
                            onClick={() => void openDetailById(row.compensatesTransactionId!)}
                          >
                            Xem giao dịch gốc
                          </button>
                        )}
                        {row.compensatedByTransactionId && (
                          <button
                            type="button"
                            onClick={() => void openDetailById(row.compensatedByTransactionId!)}
                          >
                            Xem giao dịch bù
                          </button>
                        )}
                        {canShowCompensateAction(row, isOwner) && (
                          <button type="button" onClick={() => openCompensate(row)}>
                            Bù giao dịch
                          </button>
                        )}
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        {((activeSubTab === "reservations" ? resHistory.totalPages : result.totalPages) > 1) && (
          <div className="pagination">
            <span>
              Trang {(activeSubTab === "reservations" ? resHistory.page : result.page) + 1} /{" "}
              {activeSubTab === "reservations" ? resHistory.totalPages : result.totalPages} · Tổng{" "}
              {activeSubTab === "reservations"
                ? resHistory.totalElements
                : result.totalElements}{" "}
              dòng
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
                disabled={
                  page + 1 >=
                  (activeSubTab === "reservations" ? resHistory.totalPages : result.totalPages)
                }
                onClick={() => setPage((p) => p + 1)}
              >
                Sau
              </Button>
            </div>
          </div>
        )}
      </section>

      {detailEntry && (
        <Modal
          title={`Chi tiết giao dịch · ${detailEntry.voucherCode || detailEntry.transactionId}`}
          onClose={() => setDetailEntry(null)}
          wide
        >
          <div className="stack">
            <dl className="detail-grid">
              <div>
                <dt>Mã giao dịch</dt>
                <dd>{detailEntry.transactionId}</dd>
              </div>
              <div>
                <dt>Mã phiếu / Loại phiếu</dt>
                <dd>
                  {detailEntry.voucherCode || "—"} ({detailEntry.isInitialStock ? "Tồn ban đầu" : MOVEMENT_LABELS[detailEntry.voucherType || detailEntry.movementType] ?? "Biến động khác"})
                </dd>
              </div>
              <div>
                <dt>Sản phẩm & Đơn vị</dt>
                <dd>
                  {detailEntry.sku} · {detailEntry.productName || "—"} ({unitLabel(detailEntry.unitCode)}, {detailEntry.quantityScale} chữ số thập phân)
                </dd>
              </div>
              <div>
                <dt>Biến động & Loại</dt>
                <dd>
                  {detailEntry.deltaQuantity > 0
                    ? `+${detailEntry.deltaQuantity}`
                    : detailEntry.deltaQuantity}{" "}
                  {unitLabel(detailEntry.unitCode)} ·{" "}
                  {detailEntry.isInitialStock ? "Tồn ban đầu" : MOVEMENT_LABELS[detailEntry.movementType] ?? "Biến động khác"}
                </dd>
              </div>
              <div>
                <dt>Số dư S (Trước → Sau)</dt>
                <dd>
                  {detailEntry.beforeOnHand} → {detailEntry.afterOnHand} {unitLabel(detailEntry.unitCode)}
                </dd>
              </div>
              <div>
                <dt>Đang giữ R (Trước → Sau)</dt>
                <dd>
                  {detailEntry.beforeReserved} → {detailEntry.afterReserved} {unitLabel(detailEntry.unitCode)}
                </dd>
              </div>
              <div>
                <dt>Lý do & Chi tiết</dt>
                <dd>
                  {reasonLabel(detailEntry.reasonCode)}
                  {detailEntry.reasonDetail ? ` · ${detailEntry.reasonDetail}` : ""}
                </dd>
              </div>
              <div>
                <dt>Nguồn hàng / Ghi chú</dt>
                <dd>
                  {[detailEntry.sourceName, detailEntry.note].filter(Boolean).join(" · ") || "—"}
                </dd>
              </div>
              <div>
                <dt>Tham chiếu & Người thao tác</dt>
                <dd>
                  {referenceLabel(detailEntry.referenceType)} · {detailEntry.referenceId || "—"} · Nguồn:{" "}
                  {detailEntry.actorUserId
                    ? detailEntry.actorUserId
                    : detailEntry.sourceService
                      ? `Hệ thống (${serviceLabel(detailEntry.sourceService)})`
                      : "Hệ thống"}
                </dd>
              </div>
              <div>
                <dt>Thời điểm ghi sổ</dt>
                <dd>{new Date(detailEntry.createdAt).toLocaleString("vi-VN")}</dd>
              </div>
            </dl>

            <div className="row wrap" style={{ gap: 8 }}>
              {detailEntry.compensatesTransactionId && (
                <Button
                  type="button"
                  variant="secondary"
                  disabled={detailBusy}
                  onClick={() => void openDetailById(detailEntry.compensatesTransactionId!)}
                >
                  ← Xem giao dịch gốc ({detailEntry.compensatesTransactionId.slice(0, 8)}...)
                </Button>
              )}
              {detailEntry.compensatedByTransactionId && (
                <Button
                  type="button"
                  variant="secondary"
                  disabled={detailBusy}
                  onClick={() => void openDetailById(detailEntry.compensatedByTransactionId!)}
                >
                  Xem giao dịch bù ({detailEntry.compensatedByTransactionId.slice(0, 8)}...) →
                </Button>
              )}
              {canShowCompensateAction(detailEntry, isOwner) && (
                <Button
                  type="button"
                  onClick={() => {
                    const target = detailEntry;
                    setDetailEntry(null);
                    openCompensate(target);
                  }}
                >
                  Bù giao dịch này
                </Button>
              )}
            </div>
          </div>
        </Modal>
      )}

      {compensateTarget && (
        <Modal
          title={
            compStep === "result"
              ? `Hoàn tất bù giao dịch · ${compensateTarget.voucherCode || compensateTarget.sku}`
              : compStep === "preview"
                ? `Xem trước bù giao dịch · ${compensateTarget.voucherCode || compensateTarget.sku}`
                : `Bù giao dịch · ${compensateTarget.voucherCode || compensateTarget.sku}`
          }
          onClose={() => {
            if (
              compSub.isLocked &&
              typeof window !== "undefined" &&
              !window.confirm("Giao dịch bù đang được khóa kiểm tra kết quả. Bạn vẫn muốn đóng?")
            ) {
              return;
            }
            compPreviewGenRef.current += 1;
            setCompletedCompensate(null);
            setCompensateTarget(null);
          }}
        >
          {compStep === "result" && completedCompensate ? (
            <div className="stack">
              <div
                style={{
                  background: "#ecfdf5",
                  border: "1px solid #6ee7b7",
                  padding: 12,
                  borderRadius: 8,
                  fontSize: 13,
                }}
              >
                <strong>Đã ghi nhận giao dịch bù thành công:</strong>{" "}
                {completedCompensate.compensationTransactionId}
              </div>
              <dl className="detail-grid">
                <div>
                  <dt>Giao dịch gốc</dt>
                  <dd>{completedCompensate.originalTransactionId}</dd>
                </div>
                <div>
                  <dt>Biến động bù</dt>
                  <dd>
                    <strong>
                      {completedCompensate.deltaQuantity > 0
                        ? `+${completedCompensate.deltaQuantity}`
                        : completedCompensate.deltaQuantity}{" "}
                      {unitLabel(compensateTarget.unitCode)}
                    </strong>
                  </dd>
                </div>
                <div>
                  <dt>Tồn kho (S) Trước → Sau</dt>
                  <dd>
                    {completedCompensate.beforeOnHand} →{" "}
                    <strong>{completedCompensate.afterOnHand}</strong> {unitLabel(completedCompensate.unitCode || compensateTarget.unitCode)}
                  </dd>
                </div>
                <div>
                  <dt>Đang giữ (R) · Khả dụng sau (A)</dt>
                  <dd>
                    R = {completedCompensate.afterReserved} · A ={" "}
                    <strong>{completedCompensate.afterAvailable}</strong>{" "}
                    {unitLabel(completedCompensate.unitCode || compensateTarget.unitCode)}
                  </dd>
                </div>
              </dl>
              <div className="form-actions">
                <Button
                  type="button"
                  onClick={() => {
                    setCompletedCompensate(null);
                    setCompensateTarget(null);
                    setCompStep("input");
                  }}
                >
                  Đóng
                </Button>
              </div>
            </div>
          ) : compStep === "preview" ? (
            (() => {
              const liveS = compLiveBalance?.onHandQuantity;
              const liveR = compLiveBalance?.reservedQuantity;
              const liveA = compLiveBalance?.availableQuantity;
              const initialized = Boolean(
                compLiveBalance &&
                  compLiveBalance.balanceInitialized &&
                  typeof liveS === "number" &&
                  Number.isFinite(liveS) &&
                  typeof liveR === "number" &&
                  Number.isFinite(liveR) &&
                  typeof liveA === "number" &&
                  Number.isFinite(liveA),
              );
              const projectedS =
                initialized && liveS != null
                  ? roundByScale(liveS + compProjectedDelta, compensateTarget.quantityScale)
                  : null;
              const projectedA =
                initialized && liveA != null
                  ? roundByScale(liveA + compProjectedDelta, compensateTarget.quantityScale)
                  : null;
              const insufficientLiveA =
                initialized && projectedA !== null && compProjectedDelta < 0 && projectedA < 0;
              const activeCountBlocked = Boolean(compLiveBalance?.activeCountLocked);
              const previewBlockReason = compBalanceLoading
                ? ""
                : compBalanceError
                  ? compBalanceError
                  : !initialized
                    ? "Số dư sản phẩm chưa được khởi tạo hoặc không khả dụng; không thể thực hiện bù."
                    : activeCountBlocked
                      ? "Sản phẩm đang bị khóa bởi phiên kiểm kê; không thể bù giao dịch."
                      : insufficientLiveA
                        ? `Tồn khả dụng hiện tại (${liveA} ${unitLabel(compensateTarget.unitCode)}) không đủ để bù giảm ${Math.abs(compProjectedDelta)} ${unitLabel(compensateTarget.unitCode)}.`
                        : "";
              const canConfirmComp =
                isOwner &&
                !compSub.isLocked &&
                !compBalanceLoading &&
                initialized &&
                !previewBlockReason;

              return (
                <div className="stack">
                  <div
                    style={{
                      background: "#eff6ff",
                      border: "1px solid #93c5fd",
                      padding: 12,
                      borderRadius: 8,
                      fontSize: 13,
                    }}
                  >
                    <strong>Xác nhận giao dịch bù (XN-DESIGN-02):</strong> Sau khi bù thành công, dòng gốc{" "}
                    <strong>{compensateTarget.transactionId}</strong> sẽ không thể bù lần thứ hai kể cả khi chỉ bù một phần.
                  </div>

                  {compBalanceLoading && (
                    <p className="muted" style={{ margin: 0 }}>
                      Đang tải số dư hiện tại của {compensateTarget.sku || compensateTarget.productId}...
                    </p>
                  )}

                  {previewBlockReason && (
                    <div
                      role="alert"
                      className="row between wrap"
                      style={{
                        background: "#fef2f2",
                        border: "1px solid #fca5a5",
                        padding: 10,
                        borderRadius: 8,
                        gap: 8,
                      }}
                    >
                      <span className="form-error" style={{ margin: 0 }}>
                        {previewBlockReason}
                      </span>
                      {compBalanceError && (
                        <Button
                          type="button"
                          variant="secondary"
                          onClick={() => void refreshCompLiveBalance(compensateTarget.productId)}
                        >
                          Tải lại số dư
                        </Button>
                      )}
                    </div>
                  )}

                  <dl className="detail-grid">
                    <div>
                      <dt>Giao dịch gốc (lịch sử)</dt>
                      <dd>
                        {compensateTarget.voucherCode || "—"} (
                        {compensateTarget.deltaQuantity > 0
                          ? `+${compensateTarget.deltaQuantity}`
                          : compensateTarget.deltaQuantity}{" "}
                        {unitLabel(compensateTarget.unitCode)}; S sau dòng gốc: {compensateTarget.afterOnHand}{" "}
                        {unitLabel(compensateTarget.unitCode)})
                      </dd>
                    </div>
                    <div>
                      <dt>Số lượng bù dự kiến</dt>
                      <dd>
                        <strong>
                          {compProjectedDelta > 0
                            ? `+${compProjectedDelta}`
                            : compProjectedDelta}{" "}
                          {unitLabel(compensateTarget.unitCode)}
                        </strong>
                      </dd>
                    </div>
                    <div>
                      <dt>Tồn kho thực tế hiện tại → Sau bù (S)</dt>
                      <dd>
                        {initialized && liveS !== null ? (
                          <>
                            {liveS} → <strong>{projectedS}</strong> {unitLabel(compensateTarget.unitCode)}
                          </>
                        ) : (
                          "Chưa khả dụng"
                        )}
                      </dd>
                    </div>
                    <div>
                      <dt>Đang giữ (R) & Khả dụng hiện tại → Sau bù (A)</dt>
                      <dd>
                        {initialized && liveA !== null ? (
                          <>
                            R = {liveR} · A: {liveA} →{" "}
                            <strong style={insufficientLiveA ? { color: "#b91c1c" } : undefined}>
                              {projectedA}
                            </strong>{" "}
                            {unitLabel(compensateTarget.unitCode)}
                          </>
                        ) : (
                          "Chưa khả dụng"
                        )}
                      </dd>
                    </div>
                    <div>
                      <dt>Lý do bù</dt>
                      <dd>
                        {reasonLabel(compReasonCode)} · {compReasonDetail.trim()}
                      </dd>
                    </div>
                  </dl>

                  <RecoveryBanner
                    state={compSub.state}
                    formError={compValidationError}
                    storageWarning={compSub.storageWarning}
                    refreshError={compSub.refreshError}
                    busy={compSub.isBusy}
                    onCheckStatus={() => void compSub.checkStatus()}
                    onRetryUnchanged={() => void compSub.retryUncertain(executeCompensateCall)}
                    onVerifyReentered={() =>
                      compSub.verifyMissingPayload({
                        quantity: Number(compQty),
                        reasonCode: compReasonCode.trim().toUpperCase(),
                        reasonDetail: compReasonDetail.trim(),
                      })
                    }
                    onRetryRefresh={() => loadLedger()}
                  />

                  <div className="form-actions">
                    {compSub.canEdit && (
                      <Button
                        type="button"
                        variant="secondary"
                        disabled={compSub.isSubmitting}
                        onClick={() => setCompStep("input")}
                      >
                        Quay lại sửa
                      </Button>
                    )}
                    <Button
                      type="button"
                      variant="secondary"
                      onClick={() => {
                        compPreviewGenRef.current += 1;
                        setCompensateTarget(null);
                      }}
                    >
                      Đóng
                    </Button>
                    {!compSub.isLocked && (
                      <Button
                        type="button"
                        disabled={!canConfirmComp || compSub.isSubmitting}
                        onClick={() => void handleConfirmCompensate()}
                      >
                        {compSub.isSubmitting ? "Đang xử lý..." : "Xác nhận bù giao dịch"}
                      </Button>
                    )}
                  </div>
                </div>
              );
            })()
          ) : (
            <form className="stack" onSubmit={handleMoveToCompPreview}>
              <div
                style={{
                  background: "#eff6ff",
                  border: "1px solid #93c5fd",
                  padding: 12,
                  borderRadius: 8,
                  fontSize: 13,
                }}
              >
                <strong>Chính sách bù (XN-DESIGN-02):</strong> Mỗi dòng giao dịch thủ công chỉ được
                bù thành công tối đa <strong>01 lần</strong>. Nếu bù một phần, phần còn lại sẽ không
                thể bù lần thứ hai.
              </div>
              <Field
                label={`Số lượng bù (${compensateTarget.quantityScale === 0 ? "số nguyên" : `tối đa ${compensateTarget.quantityScale} số lẻ`}, tối đa ${Math.abs(compensateTarget.deltaQuantity)} ${unitLabel(compensateTarget.unitCode)}) *`}
                value={compQty}
                disabled={!compSub.canEditInputs}
                onChange={(e) => {
                  compSub.markEdited();
                  setCompQty(e.target.value);
                }}
                inputMode="decimal"
                required
              />
              <div className="field">
                <label htmlFor="comp-reason-code">Mã lý do bù (bắt buộc) *</label>
                <select
                  id="comp-reason-code"
                  value={compReasonCode}
                  disabled={!compSub.canEditInputs}
                  onChange={(e) => {
                    compSub.markEdited();
                    setCompReasonCode(e.target.value);
                  }}
                  required
                >
                  <option value="">-- Chọn mã lý do bù --</option>
                  {COMPENSATE_REASON_CODES.map((r) => (
                    <option key={r.code} value={r.code}>
                      {r.label}
                    </option>
                  ))}
                </select>
              </div>
              <Field
                label="Lý do chi tiết (bắt buộc) *"
                value={compReasonDetail}
                disabled={!compSub.canEditInputs}
                onChange={(e) => {
                  compSub.markEdited();
                  setCompReasonDetail(e.target.value);
                }}
                placeholder="Mô tả cụ thể lý do sai sót..."
                maxLength={500}
                required
              />

              <RecoveryBanner
                state={compSub.state}
                formError={compValidationError}
                storageWarning={compSub.storageWarning}
                refreshError={compSub.refreshError}
                busy={compSub.isBusy}
                onCheckStatus={() => void compSub.checkStatus()}
                onRetryUnchanged={() => void compSub.retryUncertain(executeCompensateCall)}
                onVerifyReentered={() =>
                  compSub.verifyMissingPayload({
                    quantity: Number(compQty),
                    reasonCode: compReasonCode.trim().toUpperCase(),
                    reasonDetail: compReasonDetail.trim(),
                  })
                }
                onRetryRefresh={() => loadLedger()}
              />

              <div className="form-actions">
                <Button
                  type="button"
                  variant="secondary"
                  onClick={() => setCompensateTarget(null)}
                >
                  Hủy
                </Button>
                <Button type="submit" disabled={!compSub.canEdit || !isOwner}>
                  Xem trước giao dịch bù
                </Button>
              </div>
            </form>
          )}
        </Modal>
      )}
    </div>
  );
}
