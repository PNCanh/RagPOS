"use client";
import { unitLabel } from "@/features/products/validation";
import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from "react";
import { Badge, Button, Field, Modal } from "@/components/ui";
import { RecoveryBanner } from "@/lib/recovery-banner";
import { useOperationSubmission } from "@/lib/use-operation-recovery";
import {
  createStockInVoucher,
  createStockOutVoucher,
  getBalanceDetail,
  listBalances,
  lookupInventoryOperation,
  scanInventoryBarcode,
} from "@/features/inventory/api";
import {
  applyScannedProductToLines,
  computeProjectedVoucherLine,
  STOCK_IN_REASONS,
  STOCK_OUT_REASONS,
  reasonLabel,
  voucherLineMessage,
  validateVoucherDraft,
  type DraftVoucherLine,
} from "@/features/inventory/voucher-helpers";
import type { InventoryBalanceView, VoucherResult } from "@/types/product-inventory";

type DrawerStep = "input" | "preview" | "result";

function formatAvail(item: InventoryBalanceView): string {
  if (!item.balanceInitialized || item.availableQuantity === null) {
    return "Chưa khởi tạo";
  }
  return `${item.availableQuantity} ${unitLabel(item.unitCode)}`;
}

export function VoucherDrawer({
  tenantId,
  userId,
  mode,
  canAuthorize = true,
  onClose,
  onCreated,
  onInspectLedger,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  mode: "stock-in" | "stock-out";
  canAuthorize?: boolean;
  onClose: () => void;
  onCreated: (voucher: VoucherResult) => Promise<void> | void;
  onInspectLedger?: () => void;
  onNotify: (msg: string) => void;
}) {
  const isStockIn = mode === "stock-in";
  const opType = isStockIn ? "STOCK_IN" : "STOCK_OUT";
  const scope = `voucher-${mode}`;

  const [step, setStep] = useState<DrawerStep>("input");
  const [completedVoucher, setCompletedVoucher] = useState<VoucherResult | null>(null);

  const [barcodeInput, setBarcodeInput] = useState("");
  const [pendingScanCount, setPendingScanCount] = useState(0);
  const scanQueueRef = useRef<Promise<void>>(Promise.resolve());
  const sessionGenRef = useRef(0);
  const mountedRef = useRef(true);
  const qtyInputRefs = useRef<Record<string, HTMLInputElement | null>>({});
  const pendingFocusProductIdRef = useRef<string | null>(null);

  const [pickerQuery, setPickerQuery] = useState("");
  const [pickerResults, setPickerResults] = useState<InventoryBalanceView[]>([]);
  const [searching, setSearching] = useState(false);

  const [lines, setLines] = useState<DraftVoucherLine[]>([]);
  const [reasonCode, setReasonCode] = useState<string>(
    isStockIn ? "NEW_PURCHASE" : "INTERNAL_USE",
  );
  const [reasonDetail, setReasonDetail] = useState("");
  const [sourceName, setSourceName] = useState("");
  const [note, setNote] = useState("");

  const [lineErrors, setLineErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState("");

  const [staleIds, setStaleIds] = useState<string[]>([]);
  const [refreshing, setRefreshing] = useState(false);

  const sub = useOperationSubmission<VoucherResult>({
    tenantId,
    userId,
    operationType: opType,
    resourceScopeId: scope,
    isAuthorized: canAuthorize,
    lookupFn: lookupInventoryOperation,
    onRejected: async err => {
      if (isStockIn) return;
      const ids = [...new Set(err.lineErrors
        .filter(e => e.code === "INSUFFICIENT_AVAILABLE_STOCK")
        .map(e => e.productId))];
      if (!ids.length) return;
      const generation = sessionGenRef.current;
      setRefreshing(true);
      setStaleIds(ids);
      const results = await Promise.allSettled(ids.map(getBalanceDetail));
      if (!mountedRef.current || generation !== sessionGenRef.current) return;
      const fresh = new Map<string, InventoryBalanceView>();
      results.forEach((result, index) => {
        if (result.status === "fulfilled" && result.value.productId === ids[index]) {
          fresh.set(ids[index], result.value);
        }
      });
      setLines(prev => prev.map(line => ({ ...line, product: fresh.get(line.product.productId) ?? line.product })));
      setStaleIds(ids.filter(id => !fresh.has(id)));
      setRefreshing(false);
    },
    onSuccess: async (res) => {
      onNotify(
        isStockIn
          ? `Đã lập phiếu nhập ${res.voucherCode}.`
          : `Đã lập phiếu xuất ${res.voucherCode}${res.alertId ? " (đã gửi cảnh báo Chủ hộ)" : ""}.`,
      );
      setCompletedVoucher(res);
      setStep("result");
      await onCreated(res);
    },
    onLookupSucceeded: async (lookup) => {
      const recoveredVoucher: VoucherResult = {
        voucherId: lookup.resourceId || "",
        voucherCode: lookup.resourceCode || "",
        voucherType: isStockIn ? "STOCK_IN" : "STOCK_OUT",
        reasonCode,
        reasonDetail: reasonDetail.trim() || null,
        sourceName: sourceName.trim() || null,
        note: note.trim() || null,
        createdBy: userId,
        createdAt: lookup.updatedAt || new Date().toISOString(),
        alertId: null,
        lines: [],
        replayed: true,
      };
      onNotify(`Phiếu ${lookup.resourceCode ?? ""} đã được xác nhận hoàn tất trước đó.`);
      setCompletedVoucher(recoveredVoucher);
      setStep("result");
      await onCreated(recoveredVoucher);
    },
  });

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      sessionGenRef.current += 1;
    };
  }, []);

  useEffect(() => {
    const focusId = pendingFocusProductIdRef.current;
    if (!focusId) return;
    const el = qtyInputRefs.current[focusId];
    if (el) {
      el.focus();
      el.select();
    }
    pendingFocusProductIdRef.current = null;
  }, [lines]);

  const effectiveLineErrors: Record<string, string> = { ...lineErrors };
  for (const le of sub.lineErrors) {
    const line = lines.find(l => l.product.productId === le.productId) ?? (!le.productId && lines[le.lineIndex]);
    if (line && !effectiveLineErrors[line.product.productId]) {
      effectiveLineErrors[line.product.productId] = voucherLineMessage(le, line);
    }
  }

  const isDirty =
    step !== "result" &&
    (lines.length > 0 ||
      Boolean(reasonDetail.trim() || sourceName.trim() || note.trim()) ||
      sub.isLocked);

  useEffect(() => {
    if (!isDirty || typeof window === "undefined") return;
    const handler = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = "";
    };
    window.addEventListener("beforeunload", handler);
    return () => window.removeEventListener("beforeunload", handler);
  }, [isDirty]);

  function requestClose() {
    if (isDirty && typeof window !== "undefined") {
      const msg = sub.isLocked
        ? "Đang có thao tác phiếu kho chưa xác định kết quả (khóa chống gửi trùng). Bạn vẫn muốn đóng?"
        : "Phiếu đang nhập chưa được gửi. Bạn có chắc muốn đóng?";
      if (!window.confirm(msg)) return;
    }
    sessionGenRef.current += 1;
    onClose();
  }

  function handleBarcodeScan() {
    const trimmed = barcodeInput.trim();
    if (!trimmed || !sub.canEdit || step !== "input") return;
    setBarcodeInput("");
    setFormError("");
    const activeGen = sessionGenRef.current;
    setPendingScanCount((c) => c + 1);

    scanQueueRef.current = scanQueueRef.current
      .then(async () => {
        try {
          const found = await scanInventoryBarcode(trimmed);
          if (!mountedRef.current || sessionGenRef.current !== activeGen) return;
          let scanErr: string | undefined;
          let nextFocusId: string | null = null;
          setLines((prev) => {
            const res = applyScannedProductToLines(prev, found);
            scanErr = res.error;
            nextFocusId = res.action === "focused_decimal" ? res.focusProductId : null;
            return res.lines;
          });
          if (scanErr) {
            setFormError(scanErr);
          } else if (nextFocusId) {
            pendingFocusProductIdRef.current = nextFocusId;
          }
        } catch (err) {
          if (!mountedRef.current || sessionGenRef.current !== activeGen) return;
          setFormError(err instanceof Error ? err.message : `Không tìm thấy mã vạch "${trimmed}".`);
        } finally {
          if (mountedRef.current) {
            setPendingScanCount((c) => Math.max(0, c - 1));
          }
        }
      })
      .catch(() => {
        if (mountedRef.current) {
          setPendingScanCount((c) => Math.max(0, c - 1));
        }
      });
  }

  function handleBarcodeKeyDown(event: KeyboardEvent<HTMLInputElement>) {
    if (event.key === "Enter") {
      event.preventDefault();
      handleBarcodeScan();
    }
  }

  async function handlePickerSearch() {
    if (!sub.canEdit) return;
    setSearching(true);
    try {
      const res = await listBalances({
        q: pickerQuery,
        includeZeroDiscontinued: isStockIn,
        page: 0,
        size: 10,
      });
      setPickerResults(res.items);
    } catch (err) {
      setFormError(err instanceof Error ? err.message : "Không tìm được sản phẩm.");
    } finally {
      setSearching(false);
    }
  }

  function addProduct(product: InventoryBalanceView) {
    if (!sub.canEdit) return;
    sub.markEdited();
    setFormError("");
    const res = applyScannedProductToLines(lines, product);
    if (res.error) {
      setFormError(res.error);
      return;
    }
    setLines(res.lines);
    if (res.action === "focused_decimal" && res.focusProductId) {
      pendingFocusProductIdRef.current = res.focusProductId;
    }
  }

  function updateLineQty(productId: string, val: string) {
    if (!sub.canEdit) return;
    sub.markEdited();
    sub.setLineErrors(sub.lineErrors.filter(error => error.productId !== productId));
    setLines((prev) =>
      prev.map((l) =>
        l.product.productId === productId ? { ...l, quantityText: val } : l,
      ),
    );
    setLineErrors((prev) => {
      const copy = { ...prev };
      delete copy[productId];
      return copy;
    });
  }

  function removeLine(productId: string) {
    if (!sub.canEdit) return;
    sub.markEdited();
    sub.setLineErrors(sub.lineErrors.filter(error => error.productId !== productId));
    setStaleIds(prev => prev.filter(id => id !== productId));
    setLines((prev) => prev.filter((l) => l.product.productId !== productId));
  }

  function buildCanonicalPayload(validLines: { productId: string; quantity: number }[]) {
    return isStockIn
      ? {
          reasonCode,
          reasonDetail: reasonDetail.trim() || null,
          sourceName: sourceName.trim() || null,
          note: note.trim() || null,
          lines: validLines,
        }
      : {
          reasonCode,
          reasonDetail: reasonDetail.trim() || null,
          note: note.trim() || null,
          lines: validLines,
        };
  }

  function handleMoveToPreview(event: FormEvent) {
    event.preventDefault();
    if (!sub.canEdit || pendingScanCount > 0 || sub.isLocked) return;

    const check = validateVoucherDraft({
      mode,
      reasonCode,
      reasonDetail,
      lines,
    });
    if (check.formError) {
      setLineErrors(check.lineErrors);
      setFormError(check.formError);
      return;
    }
    setLineErrors({});
    setFormError("");
    sub.setLineErrors([]);
    setStep("preview");
  }

  async function executeVoucherCall(requestKey: string, canonicalPayload: unknown): Promise<VoucherResult> {
    if (isStockIn) {
      return createStockInVoucher(
        canonicalPayload as Parameters<typeof createStockInVoucher>[0],
        requestKey,
      );
    }
    return createStockOutVoucher(
      canonicalPayload as Parameters<typeof createStockOutVoucher>[0],
      requestKey,
    );
  }

  async function handleConfirmSubmit() {
    if (sub.isLocked || pendingScanCount > 0) return;
    const check = validateVoucherDraft({
      mode,
      reasonCode,
      reasonDetail,
      lines,
    });
    if (check.formError) {
      setLineErrors(check.lineErrors);
      setFormError(check.formError);
      setStep("input");
      return;
    }

    const payload = buildCanonicalPayload(check.validLines);
    setLineErrors({});
    setFormError("");
    await sub.submit(
      payload,
      `${isStockIn ? "Phiếu nhập" : "Phiếu xuất"} (${check.validLines.length} dòng)`,
      executeVoucherCall,
    );
  }

  function resetForAnotherVoucher() {
    sub.resetAfterResolved();
    setStaleIds([]);
    setCompletedVoucher(null);
    setLines([]);
    setReasonCode(isStockIn ? "NEW_PURCHASE" : "INTERNAL_USE");
    setReasonDetail("");
    setSourceName("");
    setNote("");
    setBarcodeInput("");
    setPickerQuery("");
    setPickerResults([]);
    setLineErrors({});
    setFormError("");
    setStep("input");
  }

  const effectiveStep: DrawerStep =
    step === "result" && completedVoucher
      ? "result"
      : sub.state.status === "RECOVERY_PAYLOAD_MISSING"
        ? "input"
        : sub.isLocked && step === "input" && lines.length === 0
          ? "preview"
          : step;

  return (
    <Modal
      title={
        effectiveStep === "result"
          ? `${isStockIn ? "Phiếu nhập" : "Phiếu xuất"} · ${completedVoucher?.voucherCode || "Hoàn tất"}`
          : effectiveStep === "preview"
            ? `Xem trước ${isStockIn ? "phiếu nhập kho" : "phiếu xuất kho"}`
            : isStockIn
              ? "Lập phiếu nhập kho"
              : "Lập phiếu xuất kho"
      }
      onClose={requestClose}
      wide
      drawer
    >
      {effectiveStep === "result" && completedVoucher ? (
        <div className="stack">
          <div
            style={{
              background: "#ecfdf5",
              border: "1px solid #6ee7b7",
              padding: 14,
              borderRadius: 8,
            }}
          >
            <div className="row between wrap">
              <div>
                <Badge tone="green">Hoàn tất ghi sổ</Badge>{" "}
                <strong style={{ marginLeft: 8 }}>{completedVoucher.voucherCode || completedVoucher.voucherId}</strong>
              </div>
              <span className="subtle">
                {new Date(completedVoucher.createdAt).toLocaleString("vi-VN")}
              </span>
            </div>
            {completedVoucher.alertId && (
              <div style={{ marginTop: 8 }}>
                <Badge tone="amber">Đã phát cảnh báo Chủ hộ ({completedVoucher.alertId})</Badge>
              </div>
            )}
          </div>

          {completedVoucher.lines.length > 0 ? (
            <div className="table-scroll">
              <table>
                <thead>
                  <tr>
                    <th>Sản phẩm</th>
                    <th>Thay đổi</th>
                    <th>Tồn kho (S) Trước → Sau</th>
                    <th>Khả dụng sau (A)</th>
                  </tr>
                </thead>
                <tbody>
                  {completedVoucher.lines.map((ln) => (
                    <tr key={ln.transactionId}>
                      <td>
                        <strong>{ln.sku || ln.productId}</strong>
                        <br />
                        <span className="subtle">{ln.productName || "—"}</span>
                      </td>
                      <td>
                        <strong>
                          {ln.deltaQuantity > 0 ? `+${ln.deltaQuantity}` : ln.deltaQuantity} {unitLabel(ln.unitCode)}
                        </strong>
                      </td>
                      <td>
                        {ln.beforeOnHand} → <strong>{ln.afterOnHand}</strong> {unitLabel(ln.unitCode)}
                      </td>
                      <td>
                        <strong>
                          {ln.afterAvailable} {unitLabel(ln.unitCode)}
                        </strong>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          ) : (
            <p className="muted">
              Giao dịch đã được máy chủ xác nhận hoàn tất theo khóa idempotency. Bạn có thể kiểm tra chi tiết trên sổ biến động kho.
            </p>
          )}

          <div className="form-actions">
            <Button type="button" variant="secondary" onClick={resetForAnotherVoucher}>
              Lập phiếu mới
            </Button>
            {onInspectLedger && (
              <Button
                type="button"
                variant="secondary"
                onClick={() => {
                  onClose();
                  onInspectLedger();
                }}
              >
                Xem sổ kho
              </Button>
            )}
            <Button type="button" onClick={onClose}>
              Đóng
            </Button>
          </div>
        </div>
      ) : effectiveStep === "preview" ? (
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
            <strong>Số liệu dự kiến tại thời điểm xem trước:</strong> Số dư thực tế sẽ được máy chủ xác nhận lại trong giao dịch ghi sổ khi bạn bấm xác nhận.
          </div>

          {lines.length > 0 && (
            <>
              <div className="detail-grid">
                <div>
                  <span className="subtle">Lý do</span>
                  <div>
                    <strong>{reasonLabel(reasonCode)}</strong>
                    {reasonDetail.trim() ? ` · ${reasonDetail.trim()}` : ""}
                  </div>
                </div>
                {isStockIn && sourceName.trim() && (
                  <div>
                    <span className="subtle">Nguồn hàng</span>
                    <div>
                      <strong>{sourceName.trim()}</strong>
                    </div>
                  </div>
                )}
              </div>

              {!isStockIn && (reasonCode === "DAMAGED" || reasonCode === "LOSS") && (
                <div
                  style={{
                    background: "#fffbeb",
                    border: "1px solid #f59e0b",
                    padding: 10,
                    borderRadius: 8,
                    fontSize: 13,
                  }}
                >
                  <strong>Cảnh báo Chủ hộ (K08):</strong> Phiếu xuất này sẽ tạo cảnh báo bền vững gửi Chủ hộ khi ghi sổ thành công.
                </div>
              )}

              <div className="table-scroll">
                <table>
                  <thead>
                    <tr>
                      <th>Sản phẩm</th>
                      <th>SL</th>
                      <th>S hiện tại → dự kiến</th>
                      <th>A hiện tại → dự kiến</th>
                    </tr>
                  </thead>
                  <tbody>
                    {lines.map((line) => {
                      const message = effectiveLineErrors[line.product.productId];
                      const stale = staleIds.includes(line.product.productId);
                      const qty = Number(line.quantityText);
                      const proj = computeProjectedVoucherLine(mode, line.product, qty);
                      return (
                        <tr key={line.product.productId}>
                          <td>
                            <strong>{line.product.sku}</strong> · {line.product.productName}
                            {message && <p role="alert" className="form-error">{message}</p>}
                          </td>
                          <td>
                            <strong>
                              {qty} {unitLabel(line.product.unitCode)}
                            </strong>
                          </td>
                          {message || stale ? <td colSpan={2}>
                            {stale ? (refreshing ? "Đang tải lại số dư…" : "Số dư cũ, chưa thể tải lại.") :
                              `Tồn hiện tại ${proj.currentOnHand ?? "—"} · Khả dụng ${proj.currentAvailable ?? "—"}`}
                          </td> : <><td>
                            {proj.currentOnHand ?? "Chưa khởi tạo"} →{" "}
                            <strong>{proj.projectedOnHand ?? "—"}</strong> {unitLabel(line.product.unitCode)}
                          </td>
                          <td>
                            {proj.currentAvailable ?? "Chưa khởi tạo"} →{" "}
                            <strong>{proj.projectedAvailable ?? "—"}</strong> {unitLabel(line.product.unitCode)}
                          </td></>}
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            </>
          )}

          <RecoveryBanner
            state={sub.state}
            formError={formError}
            storageWarning={sub.storageWarning}
            refreshError={sub.refreshError}
            busy={sub.isBusy}
            onCheckStatus={() => void sub.checkStatus()}
            onRetryUnchanged={() => void sub.retryUncertain(executeVoucherCall)}
            onVerifyReentered={() => {
              const check = validateVoucherDraft({ mode, reasonCode, reasonDetail, lines });
              if (!check.formError) {
                sub.verifyMissingPayload(buildCanonicalPayload(check.validLines));
              }
            }}
            onRetryRefresh={() => void (completedVoucher && onCreated(completedVoucher))}
          />

          <div className="form-actions">
            {sub.canEdit && (
              <Button
                type="button"
                variant="secondary"
                disabled={sub.isSubmitting || refreshing}
                onClick={() => setStep("input")}
              >
                Quay lại chỉnh sửa
              </Button>
            )}
            <Button type="button" variant="secondary" onClick={requestClose}>
              {sub.isLocked ? "Đóng (giữ khóa)" : "Hủy"}
            </Button>
            {!sub.isLocked && (
              <Button
                type="button"
                disabled={sub.isSubmitting || refreshing || !!sub.lineErrors.length || !canAuthorize}
                onClick={() => void handleConfirmSubmit()}
              >
                {sub.isSubmitting
                  ? "Đang ghi sổ..."
                  : isStockIn
                    ? "Xác nhận ghi sổ nhập"
                    : "Xác nhận ghi sổ xuất"}
              </Button>
            )}
          </div>
        </div>
      ) : (
        <form className="stack" onSubmit={handleMoveToPreview}>
          <div className="row" style={{ alignItems: "flex-end" }}>
            <div style={{ flex: 1 }}>
              <Field
                label="Quét hoặc nhập mã vạch (Enter để thêm)"
                value={barcodeInput}
                disabled={!sub.canEditInputs}
                onChange={(e) => setBarcodeInput(e.target.value)}
                onKeyDown={handleBarcodeKeyDown}
                placeholder="Quét barcode..."
              />
            </div>
            <Button
              type="button"
              variant="secondary"
              disabled={!sub.canEditInputs || !barcodeInput.trim()}
              onClick={handleBarcodeScan}
            >
              {pendingScanCount > 0 ? `Đang quét (${pendingScanCount})...` : "Quét"}
            </Button>
          </div>

          <div className="row" style={{ alignItems: "flex-end" }}>
            <div style={{ flex: 1 }}>
              <Field
                label="Tìm nhanh sản phẩm theo tên hoặc SKU"
                value={pickerQuery}
                disabled={!sub.canEditInputs}
                onChange={(e) => setPickerQuery(e.target.value)}
                placeholder="Nhập tên hoặc SKU..."
              />
            </div>
            <Button
              type="button"
              variant="secondary"
              disabled={searching || !sub.canEditInputs}
              onClick={() => void handlePickerSearch()}
            >
              {searching ? "Đang tìm..." : "Tìm"}
            </Button>
          </div>

          {pickerResults.length > 0 && (
            <div className="product-picker-list" style={{ maxHeight: 160 }}>
              {pickerResults.map((p) => {
                const blockedOut = !isStockIn && !p.balanceInitialized;
                return (
                  <button
                    type="button"
                    key={p.productId}
                    onClick={() => addProduct(p)}
                    disabled={p.activeCountLocked || blockedOut || !sub.canEditInputs}
                  >
                    <div>
                      <strong>{p.sku}</strong> · {p.productName}{" "}
                      {p.activeCountLocked && <Badge tone="red">Đang kiểm kê</Badge>}
                      {blockedOut && <Badge tone="gray">Chưa khởi tạo tồn</Badge>}
                    </div>
                    <span className="subtle">Khả dụng: {formatAvail(p)}</span>
                  </button>
                );
              })}
            </div>
          )}

          <div className="field">
            <label htmlFor="voucher-reason">Lý do {isStockIn ? "nhập kho" : "xuất kho"} *</label>
            <select
              id="voucher-reason"
              value={reasonCode}
              disabled={!sub.canEditInputs}
              onChange={(e) => {
                sub.markEdited();
                setReasonCode(e.target.value);
              }}
            >
              {(isStockIn ? STOCK_IN_REASONS : STOCK_OUT_REASONS).map((r) => (
                <option key={r.code} value={r.code}>
                  {r.label}
                </option>
              ))}
            </select>
          </div>

          {!isStockIn && (reasonCode === "DAMAGED" || reasonCode === "LOSS") && (
            <div style={{ background: "#fffbeb", border: "1px solid #f59e0b", padding: 10, borderRadius: 8 }}>
              <small>
                <strong>Lưu ý K08:</strong> Phiếu xuất với lý do hư hỏng / mất mát sẽ tự động gửi cảnh báo tới Chủ hộ.
              </small>
            </div>
          )}

          <Field
            label={reasonCode === "OTHER" ? "Chi tiết lý do (bắt buộc) *" : "Chi tiết lý do"}
            value={reasonDetail}
            disabled={!sub.canEditInputs}
            onChange={(e) => {
              sub.markEdited();
              setReasonDetail(e.target.value);
            }}
            placeholder="Nhập mô tả chi tiết..."
            maxLength={500}
          />

          {isStockIn && (
            <Field
              label="Nguồn hàng / Nhà cung cấp"
              value={sourceName}
              disabled={!sub.canEditInputs}
              onChange={(e) => {
                sub.markEdited();
                setSourceName(e.target.value);
              }}
              placeholder="Ví dụ: NPP Minh Phát..."
              maxLength={200}
            />
          )}

          <Field
            label="Ghi chú"
            value={note}
            disabled={!sub.canEditInputs}
            onChange={(e) => {
              sub.markEdited();
              setNote(e.target.value);
            }}
            placeholder="Ghi chú nội bộ..."
          />

          <div>
            <h3>Danh sách hàng hóa ({lines.length})</h3>
            {lines.length === 0 ? (
              <p className="muted" style={{ marginTop: 6 }}>
                Chưa chọn sản phẩm nào. Quét mã vạch hoặc tìm sản phẩm ở trên.
              </p>
            ) : (
              <div className="stack" style={{ gap: 10, marginTop: 10 }}>
                {lines.map((line) => (
                  <div className="history-entry" key={line.product.productId}>
                    <div className="row between">
                      <strong>
                        {line.product.sku} · {line.product.productName}
                      </strong>
                      <button
                        type="button"
                        className="subtle"
                        disabled={!sub.canEditInputs}
                        onClick={() => removeLine(line.product.productId)}
                      >
                        Xóa
                      </button>
                    </div>
                    <div className="row between wrap" style={{ marginTop: 8 }}>
                      <span className="subtle">
                        Đơn vị: {unitLabel(line.product.unitCode)}
                        {line.product.quantityScale > 0 ? " (số thập phân ≤ 3 chữ số)" : ""} · Khả dụng:{" "}
                        {staleIds.includes(line.product.productId) ? "Số dư cũ, cần tải lại" : formatAvail(line.product)}
                      </span>
                      <input
                        ref={(el) => {
                          qtyInputRefs.current[line.product.productId] = el;
                        }}
                        aria-label={`Số lượng cho ${line.product.productName}`}
                        value={line.quantityText}
                        disabled={!sub.canEditInputs}
                        placeholder={line.product.quantityScale > 0 ? "Nhập SL (vd: 1.25)" : "1"}
                        onChange={(e) => updateLineQty(line.product.productId, e.target.value)}
                        inputMode="decimal"
                        style={{
                          width: 140,
                          padding: "6px 10px",
                          border: "1px solid var(--line)",
                          borderRadius: 6,
                        }}
                      />
                    </div>
                    {effectiveLineErrors[line.product.productId] && (
                      <div className="field-error" style={{ marginTop: 4 }}>
                        {effectiveLineErrors[line.product.productId]}
                      </div>
                    )}
                  </div>
                ))}
              </div>
            )}
          </div>

          <RecoveryBanner
            state={sub.state}
            formError={formError}
            storageWarning={sub.storageWarning}
            refreshError={sub.refreshError}
            busy={sub.isBusy}
            onCheckStatus={() => void sub.checkStatus()}
            onRetryUnchanged={() => void sub.retryUncertain(executeVoucherCall)}
            onVerifyReentered={() => {
              const check = validateVoucherDraft({ mode, reasonCode, reasonDetail, lines });
              if (!check.formError) {
                sub.verifyMissingPayload(buildCanonicalPayload(check.validLines));
              }
            }}
            onRetryRefresh={() => void (completedVoucher && onCreated(completedVoucher))}
          />

          <div className="form-actions">
            <Button type="button" variant="secondary" onClick={requestClose}>
              Hủy
            </Button>
            <Button
              type="submit"
              disabled={!sub.canEdit || pendingScanCount > 0 || !canAuthorize}
            >
              {pendingScanCount > 0 ? "Đang chờ quét mã..." : "Xem trước phiếu"}
            </Button>
          </div>
        </form>
      )}
    </Modal>
  );
}
