"use client";
import { unitLabel } from "@/features/products/validation";
import { useCallback, useEffect, useMemo, useState, type FormEvent } from "react";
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
  listBalances,
  lookupInventoryOperation,
  scanInventoryBarcode,
  updateBalanceThreshold,
} from "@/features/inventory/api";
import { ProductReservationsDrawer } from "@/features/inventory/product-reservations-drawer";
import { ReconciliationPanel } from "@/features/inventory/reconciliation-panel";
import { VoucherDrawer } from "@/features/inventory/voucher-drawer";
import { validateQuantityByScale } from "@/features/products/validation";
import type {
  BalanceListResponse,
  InventoryBalanceView,
  StockStatus,
} from "@/types/product-inventory";

function stockStatusBadge(status: StockStatus | null, initialized: boolean) {
  if (!initialized || !status) {
    return <Badge tone="gray">Chưa khởi tạo</Badge>;
  }
  switch (status) {
    case "OUT_OF_STOCK":
      return <Badge tone="red">Hết hàng</Badge>;
    case "ALL_RESERVED":
      return <Badge tone="amber">Đã giữ hết</Badge>;
    case "LOW_STOCK":
      return <Badge tone="amber">Sắp hết</Badge>;
    case "NORMAL":
      return <Badge tone="green">Bình thường</Badge>;
  }
}

function thresholdLabel(min: number | null) {
  if (min === null) return "Chưa đặt";
  if (min === 0) return "Tắt cảnh báo (0)";
  return String(min);
}

function formatAvailableText(item: InventoryBalanceView): string {
  if (!item.balanceInitialized || item.availableQuantity === null) {
    return "Chưa khởi tạo";
  }
  return `${item.availableQuantity} ${unitLabel(item.unitCode)}`;
}

export function InventoryBalanceTab({
  tenantId,
  userId,
  isOwner,
  permissions,
  onInspectLedger,
  onStartCount,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  isOwner: boolean;
  permissions: string[];
  onInspectLedger: (productId: string) => void;
  onStartCount?: (item: InventoryBalanceView) => void;
  onNotify: (msg: string) => void;
}) {
  const canStockIn = permissions.includes("inventory.stock_in");
  const canStockOut = permissions.includes("inventory.stock_out");
  const canThreshold = isOwner && permissions.includes("inventory.threshold.manage");
  const canCount = permissions.includes("inventory.count");

  const [query, setQuery] = useState("");
  const [underThresholdOnly, setUnderThresholdOnly] = useState(false);
  const [includeZeroDiscontinued, setIncludeZeroDiscontinued] = useState(false);
  const [page, setPage] = useState(0);

  const [quickBarcode, setQuickBarcode] = useState("");
  const [data, setData] = useState<BalanceListResponse>({
    items: [],
    page: 0,
    size: 20,
    totalElements: 0,
    totalPages: 0,
    fetchedAt: "",
  });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");

  const [drawerMode, setDrawerMode] = useState<"stock-in" | "stock-out" | null>(null);
  const [thresholdTarget, setThresholdTarget] = useState<InventoryBalanceView | null>(null);
  const [reservationsTarget, setReservationsTarget] = useState<InventoryBalanceView | null>(null);
  const [thresholdMode, setThresholdMode] = useState<"number" | "clear">("number");
  const [thresholdInput, setThresholdInput] = useState("");
  const [thresholdValidationError, setThresholdValidationError] = useState("");

  const [reloadTick, setReloadTick] = useState(0);
  const [pendingTick, setPendingTick] = useState(0);

  const loadBalances = useCallback(() => {
    setReloadTick((t) => t + 1);
  }, []);

  const refreshBalancesAsync = useCallback(async () => {
    const res = await listBalances({
      q: query,
      underThreshold: underThresholdOnly ? true : undefined,
      includeZeroDiscontinued,
      page,
      size: 20,
    });
    setData(res);
    setError("");
  }, [includeZeroDiscontinued, page, query, underThresholdOnly]);

  const pendingInventoryOps: ActiveRecoveryEntry[] = useMemo(() => {
    void drawerMode;
    void thresholdTarget;
    void reloadTick;
    void pendingTick;
    return inflightRecoveryStore
      .listActiveForUser(tenantId, userId)
      .filter((e) =>
        ["STOCK_IN", "STOCK_OUT", "UPDATE_THRESHOLD"].includes(e.ctx.operationType),
      );
  }, [tenantId, userId, drawerMode, thresholdTarget, reloadTick, pendingTick]);

  const thresholdSub = useOperationSubmission<InventoryBalanceView>({
    tenantId,
    userId,
    operationType: "UPDATE_THRESHOLD",
    resourceScopeId: thresholdTarget ? `thr-${thresholdTarget.productId}` : null,
    isAuthorized: canThreshold,
    lookupFn: lookupInventoryOperation,
    onSuccess: async () => {
      onNotify(
        thresholdTarget
          ? `Đã cập nhật ngưỡng tồn kho cho ${thresholdTarget.sku}.`
          : "Đã cập nhật ngưỡng tồn kho.",
      );
      setThresholdTarget(null);
      loadBalances();
    },
    onLookupSucceeded: async () => {
      onNotify("Cập nhật ngưỡng trước đó đã được xác nhận hoàn tất.");
      setThresholdTarget(null);
      loadBalances();
    },
  });

  useEffect(() => {
    let active = true;
    listBalances({
      q: query,
      underThreshold: underThresholdOnly ? true : undefined,
      includeZeroDiscontinued,
      page,
      size: 20,
    })
      .then((res) => {
        if (!active) return;
        setData(res);
        setError("");
      })
      .catch((err) => {
        if (!active) return;
        setError(err instanceof Error ? err.message : "Không tải được danh sách tồn kho.");
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [query, underThresholdOnly, includeZeroDiscontinued, page, reloadTick]);

  async function handleQuickScan(event: FormEvent) {
    event.preventDefault();
    if (!quickBarcode.trim()) return;
    try {
      const bal = await scanInventoryBarcode(quickBarcode);
      setQuery(bal.sku);
      setPage(0);
      onNotify(`${bal.sku} (${bal.productName}): Khả dụng ${formatAvailableText(bal)}`);
    } catch (err) {
      onNotify(err instanceof Error ? err.message : "Không tìm thấy mã vạch.");
    }
  }

  function openThresholdModal(item: InventoryBalanceView) {
    setThresholdTarget(item);
    if (item.minimumQuantity === null) {
      setThresholdMode("clear");
      setThresholdInput("0");
    } else {
      setThresholdMode("number");
      setThresholdInput(String(item.minimumQuantity));
    }
    setThresholdValidationError("");
  }

  async function handleSaveThreshold(event: FormEvent) {
    event.preventDefault();
    if (!thresholdTarget || !canThreshold || thresholdSub.isLocked) return;

    let nextMin: number | null = null;
    if (thresholdMode === "number") {
      const check = validateQuantityByScale(thresholdInput, thresholdTarget.quantityScale, {
        allowZero: true,
        label: "Ngưỡng tồn tối thiểu",
      });
      if (check.error || check.value == null) {
        setThresholdValidationError(check.error ?? "Ngưỡng không hợp lệ.");
        return;
      }
      nextMin = check.value;
    }

    setThresholdValidationError("");
    await thresholdSub.submit(
      { productId: thresholdTarget.productId, minimumQuantity: nextMin },
      `Ngưỡng tối thiểu ${thresholdTarget.sku}`,
      (requestKey, canonicalPayload) => {
        const body = canonicalPayload as { productId: string; minimumQuantity: number | null };
        return updateBalanceThreshold(body.productId, body.minimumQuantity, requestKey);
      },
    );
  }

  return (
    <div className="stack">
      <PageHeading
        title="Tồn kho & Phiếu nhập xuất"
        description="Theo dõi S (Tồn kho), R (Đang giữ), A = S - R (Khả dụng), ngưỡng cảnh báo và lập phiếu nhập/xuất."
        actions={
          <>
            {canStockIn && (
              <Button onClick={() => setDrawerMode("stock-in")}>+ Nhập kho</Button>
            )}
            {canStockOut && (
              <Button variant="secondary" onClick={() => setDrawerMode("stock-out")}>
                − Xuất kho
              </Button>
            )}
          </>
        }
      />

      <PendingOperationsPanel
        entries={pendingInventoryOps}
        permissions={permissions}
        isOwner={isOwner}
        onEntriesChanged={() => setPendingTick((t) => t + 1)}
        onRefreshData={refreshBalancesAsync}
        onNotify={onNotify}
        extraActions={
          <div className="row wrap" style={{ gap: 8 }}>
            {pendingInventoryOps.some((o) => o.ctx.operationType === "STOCK_IN") && canStockIn && (
              <Button variant="secondary" onClick={() => setDrawerMode("stock-in")}>
                Mở đối chiếu phiếu nhập
              </Button>
            )}
            {pendingInventoryOps.some((o) => o.ctx.operationType === "STOCK_OUT") && canStockOut && (
              <Button variant="secondary" onClick={() => setDrawerMode("stock-out")}>
                Mở đối chiếu phiếu xuất
              </Button>
            )}
          </div>
        }
      />

      <section className="panel">
        <div className="panel-toolbar wrap">
          <SearchInput
            value={query}
            onChange={(val) => {
              setPage(0);
              setQuery(val);
            }}
            placeholder="Tìm tồn kho theo tên, SKU, mã vạch..."
          />
          <form className="row" onSubmit={handleQuickScan} style={{ gap: 6 }}>
            <input
              aria-label="Quét nhanh mã vạch tồn kho"
              value={quickBarcode}
              onChange={(e) => setQuickBarcode(e.target.value)}
              placeholder="Quét barcode..."
              style={{
                border: "1px solid var(--line)",
                borderRadius: 8,
                padding: "8px 12px",
                minHeight: 40,
              }}
            />
            <Button type="submit" variant="secondary">
              Quét
            </Button>
          </form>
          <label className="row" style={{ gap: 6, fontSize: 13 }}>
            <input
              type="checkbox"
              checked={underThresholdOnly}
              onChange={(e) => {
                setPage(0);
                setUnderThresholdOnly(e.target.checked);
              }}
            />
            Dưới ngưỡng
          </label>
          <label className="row" style={{ gap: 6, fontSize: 13 }}>
            <input
              type="checkbox"
              checked={includeZeroDiscontinued}
              onChange={(e) => {
                setPage(0);
                setIncludeZeroDiscontinued(e.target.checked);
              }}
            />
            Hiện hàng ngừng bán hết tồn
          </label>
          <Button variant="secondary" onClick={() => void loadBalances()}>
            Làm mới
          </Button>
        </div>

        {error ? (
          <div className="panel-body row between wrap" style={{ gap: 10 }}>
            <p className="form-error" role="alert" style={{ margin: 0 }}>
              {error}
            </p>
            <Button variant="secondary" onClick={() => void loadBalances()}>
              Thử lại
            </Button>
          </div>
        ) : loading ? (
          <div className="panel-body muted">Đang tải dữ liệu tồn kho...</div>
        ) : data.items.length === 0 ? (
          <EmptyState text="Không có bản ghi tồn kho phù hợp bộ lọc." />
        ) : (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>SKU / Sản phẩm</th>
                  <th>Tồn kho (S)</th>
                  <th>Đang giữ (R)</th>
                  <th>Khả dụng (A)</th>
                  <th>Ngưỡng</th>
                  <th>Trạng thái</th>
                  <th>Thao tác</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((item) => (
                  <tr key={item.productId}>
                    <td>
                      <strong>{item.sku}</strong> · {item.productName}
                      <br />
                      <span className="subtle">
                        Đơn vị: {unitLabel(item.unitCode)}
                        {item.productStatus === "DISCONTINUED" ? " · Ngừng bán" : ""}
                        {item.activeCountLocked ? " · Đang kiểm kê" : ""}
                      </span>
                    </td>
                    <td>
                      {item.balanceInitialized && item.onHandQuantity !== null
                        ? `${item.onHandQuantity} ${unitLabel(item.unitCode)}`
                        : "Chưa khởi tạo"}
                    </td>
                    <td>
                      {item.balanceInitialized && item.reservedQuantity !== null ? (
                        item.reservedQuantity > 0 ? (
                          <button
                            type="button"
                            onClick={() => setReservationsTarget(item)}
                            aria-label={`Xem chi tiết giữ hàng ${item.sku}`}
                            style={{
                              background: "none",
                              border: "none",
                              padding: 0,
                              cursor: "pointer",
                              color: "var(--accent, #2563eb)",
                              textDecoration: "underline",
                              font: "inherit",
                              fontWeight: 600,
                            }}
                          >
                            {item.reservedQuantity} {unitLabel(item.unitCode)}
                          </button>
                        ) : (
                          `${item.reservedQuantity} ${unitLabel(item.unitCode)}`
                        )
                      ) : (
                        "Chưa khởi tạo"
                      )}
                    </td>
                    <td>
                      <strong>{formatAvailableText(item)}</strong>
                    </td>
                    <td>{thresholdLabel(item.minimumQuantity)}</td>
                    <td>
                      <div className="row wrap" style={{ gap: 6 }}>
                        {stockStatusBadge(item.stockStatus, item.balanceInitialized)}
                        {item.isUnderThreshold && item.stockStatus !== "LOW_STOCK" && (
                          <Badge tone="amber">Dưới ngưỡng</Badge>
                        )}
                        {item.activeCountLocked && <Badge tone="blue">Đang kiểm kê</Badge>}
                        {item.hasPendingNegativeAdjustment && (
                          <Badge tone="red">Có điều chỉnh giảm chờ duyệt</Badge>
                        )}
                      </div>
                    </td>
                    <td>
                      <div className="table-actions">
                        <button type="button" onClick={() => onInspectLedger(item.productId)}>
                          Lịch sử kho
                        </button>
                        {canCount &&
                          onStartCount &&
                          item.balanceInitialized &&
                          (item.productStatus !== "DISCONTINUED" ||
                            (item.onHandQuantity ?? 0) > 0) && (
                            <button type="button" onClick={() => onStartCount(item)}>
                              Kiểm kê
                            </button>
                          )}
                        {canThreshold && (
                          <button type="button" onClick={() => openThresholdModal(item)}>
                            Ngưỡng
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

        {data.totalPages > 1 && (
          <div className="pagination">
            <span>
              Trang {data.page + 1} / {data.totalPages} · Tổng {data.totalElements} sản phẩm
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
      </section>

      {isOwner && (
        <ReconciliationPanel
          tenantId={tenantId}
          userId={userId}
          isOwner={isOwner}
          onChanged={() => void loadBalances()}
          onNotify={onNotify}
        />
      )}

      {reservationsTarget && (
        <ProductReservationsDrawer
          product={reservationsTarget}
          onClose={() => setReservationsTarget(null)}
        />
      )}

      {drawerMode && (
        <VoucherDrawer
          tenantId={tenantId}
          userId={userId}
          mode={drawerMode}
          canAuthorize={drawerMode === "stock-in" ? canStockIn : canStockOut}
          onClose={() => setDrawerMode(null)}
          onCreated={() => void loadBalances()}
          onInspectLedger={() => onInspectLedger("")}
          onNotify={onNotify}
        />
      )}

      {thresholdTarget && (
        <Modal
          title={`Cài đặt ngưỡng · ${thresholdTarget.sku}`}
          onClose={() => setThresholdTarget(null)}
        >
          <form className="stack" onSubmit={handleSaveThreshold}>
            <p className="muted">
              Sản phẩm: <strong>{thresholdTarget.productName}</strong> (khả dụng hiện tại:{" "}
              {formatAvailableText(thresholdTarget)})
            </p>
            <div className="stack" style={{ gap: 8 }}>
              <label className="row" style={{ gap: 8 }}>
                <input
                  type="radio"
                  name="thrMode"
                  checked={thresholdMode === "number"}
                  disabled={!thresholdSub.canEdit}
                  onChange={() => {
                    thresholdSub.markEdited();
                    setThresholdMode("number");
                  }}
                />
                Đặt giá trị ngưỡng cụ thể (nhập 0 để tắt cảnh báo)
              </label>
              <label className="row" style={{ gap: 8 }}>
                <input
                  type="radio"
                  name="thrMode"
                  checked={thresholdMode === "clear"}
                  disabled={!thresholdSub.canEdit}
                  onChange={() => {
                    thresholdSub.markEdited();
                    setThresholdMode("clear");
                  }}
                />
                Bỏ ngưỡng (để trống / null)
              </label>
            </div>
            {thresholdMode === "number" && (
              <Field
                label={`Ngưỡng tối thiểu (${unitLabel(thresholdTarget.unitCode)})`}
                value={thresholdInput}
                disabled={!thresholdSub.canEditInputs}
                onChange={(e) => {
                  thresholdSub.markEdited();
                  setThresholdInput(e.target.value);
                }}
                inputMode="decimal"
                placeholder={thresholdTarget.quantityScale === 0 ? "0" : "0.000"}
                error={thresholdValidationError || thresholdSub.fieldErrors.minimumQuantity}
              />
            )}

            <RecoveryBanner
              state={thresholdSub.state}
              formError={thresholdMode === "clear" ? thresholdValidationError : undefined}
              storageWarning={thresholdSub.storageWarning}
              refreshError={thresholdSub.refreshError}
              busy={thresholdSub.isBusy}
              onCheckStatus={() => void thresholdSub.checkStatus()}
              onRetryUnchanged={() =>
                void thresholdSub.retryUncertain((key, payload) => {
                  const body = payload as { productId: string; minimumQuantity: number | null };
                  return updateBalanceThreshold(body.productId, body.minimumQuantity, key);
                })
              }
              onVerifyReentered={() => {
                const nextMin =
                  thresholdMode === "clear" ? null : Number(thresholdInput.trim());
                thresholdSub.verifyMissingPayload({
                  productId: thresholdTarget.productId,
                  minimumQuantity: nextMin,
                });
              }}
              onRetryRefresh={() => void loadBalances()}
            />

            <div className="form-actions">
              <Button
                type="button"
                variant="secondary"
                onClick={() => setThresholdTarget(null)}
              >
                {thresholdSub.isLocked ? "Đóng (giữ trạng thái khóa)" : "Hủy"}
              </Button>
              <Button
                type="submit"
                disabled={thresholdSub.isLocked || !canThreshold}
              >
                {thresholdSub.isSubmitting ? "Đang lưu..." : "Lưu ngưỡng"}
              </Button>
            </div>
          </form>
        </Modal>
      )}
    </div>
  );
}
