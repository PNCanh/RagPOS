"use client";
import { unitLabel, initialStockLabel, productActionLabel, productSnapshotLabel } from "@/features/products/validation";
import { useCallback, useEffect, useRef, useState } from "react";
import {
  Badge,
  Button,
  EmptyState,
  Modal,
  PageHeading,
  SearchInput,
} from "@/components/ui";
import { downloadExcel, formatMoney } from "@/lib/format";
import {
  applyApiRejectionOutcome,
  inflightRecoveryStore,
  isLockedStatus,
  onDefinitiveBusinessReject,
  onLookupResult,
  onSucceeded,
  onUncertainOrTransientError,
  retryUnchangedSubmit,
  verifyReenteredPayloadForMissingRecovery,
  type ActiveRecoveryEntry,
  type SubmissionState,
} from "@/lib/submission-guard";
import { ApiError } from "@/lib/api-client";
import { PendingOperationsPanel } from "@/lib/pending-operations-panel";
import { RecoveryBanner } from "@/lib/recovery-banner";
import {
  changeProductStatus,
  fetchProductExportRows,
  getProductDetail,
  listCategories,
  lookupProductOperation,
  retryInitialStock,
  searchProducts,
} from "@/features/products/api";
import { CategoryManagerModal } from "@/features/products/category-manager";
import { ProductFormModal } from "@/features/products/product-form-modal";
import { buildProductExportRows, statusLabelVi } from "@/features/products/validation";
import type {
  CategoryRecord,
  InitialStockStatusView,
  PagedResult,
  ProductDetailView,
  ProductStatus,
  ProductView,
} from "@/types/product-inventory";

interface ProductRowRecovery {
  productId: string;
  operationType: "CHANGE_PRODUCT_STATUS" | "RETRY_INITIAL_STOCK";
  scope: string;
  state: SubmissionState;
}

type StatusChangeCanonicalPayload = {
  action: "discontinue" | "reactivate";
  productId: string;
  expectedVersion: number;
};

function scanProductRecoveries(tenantId: string, userId: string): {
  rowRecovery: ProductRowRecovery | null;
  pendingModalOps: ActiveRecoveryEntry[];
} {
  const active = inflightRecoveryStore.listActiveForUser(tenantId, userId);
  const productOps = active.filter((entry) =>
    [
      "CREATE_PRODUCT",
      "UPDATE_PRODUCT",
      "CHANGE_PRODUCT_STATUS",
      "RETRY_INITIAL_STOCK",
      "CREATE_CATEGORY",
      "UPDATE_CATEGORY",
    ].includes(entry.ctx.operationType),
  );
  const rowOp = productOps.find(
    (e) =>
      e.ctx.operationType === "CHANGE_PRODUCT_STATUS" ||
      e.ctx.operationType === "RETRY_INITIAL_STOCK",
  );
  let rowRecovery: ProductRowRecovery | null = null;
  if (rowOp) {
    const scope = rowOp.ctx.resourceScopeId ?? "";
    const productId = scope.startsWith("status-")
      ? scope.slice("status-".length)
      : scope.startsWith("retry-init-")
        ? scope.slice("retry-init-".length)
        : "";
    rowRecovery = {
      productId,
      operationType: rowOp.ctx.operationType as ProductRowRecovery["operationType"],
      scope: scope || "global",
      state: rowOp.state,
    };
  }
  return {
    rowRecovery,
    pendingModalOps: productOps.filter(
      (e) =>
        e.ctx.operationType !== "CHANGE_PRODUCT_STATUS" &&
        e.ctx.operationType !== "RETRY_INITIAL_STOCK",
    ),
  };
}

export function ProductCatalogTab({
  tenantId,
  userId,
  permissions,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  permissions: string[];
  onNotify: (msg: string) => void;
}) {
  const canManage = permissions.includes("product.manage");
  const canStockIn = permissions.includes("inventory.stock_in");
  const canExport =
    permissions.includes("product.read") && permissions.includes("product.export");

  const [query, setQuery] = useState("");
  const [categoryId, setCategoryId] = useState("");
  const [statusFilter, setStatusFilter] = useState<ProductStatus | "">("");
  const [page, setPage] = useState(0);

  const [categories, setCategories] = useState<CategoryRecord[]>([]);
  const [result, setResult] = useState<PagedResult<ProductView>>({
    items: [],
    page: 0,
    size: 20,
    totalElements: 0,
    totalPages: 0,
  });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [exporting, setExporting] = useState(false);

  const [showCategories, setShowCategories] = useState(false);
  const [formState, setFormState] = useState<
    { mode: "create" } | { mode: "edit"; product: ProductView } | null
  >(null);
  const [detail, setDetail] = useState<ProductDetailView | null>(null);
  const [busyProductId, setBusyProductId] = useState<string | null>(null);
  const recoveryCtxSig = `${tenantId}|${userId}|${formState ? "f" : ""}|${showCategories ? "c" : ""}`;
  const [prevRecoveryCtxSig, setPrevRecoveryCtxSig] = useState(recoveryCtxSig);
  const [rowRecovery, setRowRecovery] = useState<ProductRowRecovery | null>(
    () => scanProductRecoveries(tenantId, userId).rowRecovery,
  );
  const [rowRefreshError, setRowRefreshError] = useState<string | null>(null);
  const [pendingModalOps, setPendingModalOps] = useState<ActiveRecoveryEntry[]>(
    () => scanProductRecoveries(tenantId, userId).pendingModalOps,
  );
  if (prevRecoveryCtxSig !== recoveryCtxSig) {
    setPrevRecoveryCtxSig(recoveryCtxSig);
    const scanned = scanProductRecoveries(tenantId, userId);
    setRowRecovery(scanned.rowRecovery);
    setPendingModalOps(scanned.pendingModalOps);
  }
  const autoLookedUpRowKeysRef = useRef<Set<string>>(new Set());

  const [reloadTick, setReloadTick] = useState(0);

  const [pendingOpsTick, setPendingOpsTick] = useState(0);
  const rescanRecoveries = useCallback(() => {
    const scanned = scanProductRecoveries(tenantId, userId);
    setRowRecovery(scanned.rowRecovery);
    setPendingModalOps(scanned.pendingModalOps);
    setPendingOpsTick((t) => t + 1);
  }, [tenantId, userId]);

  const refreshCatalogAsync = useCallback(async () => {
    const [cats, prods] = await Promise.all([
      listCategories(),
      searchProducts({
        q: query,
        categoryId: categoryId || undefined,
        status: statusFilter,
        page,
        size: 20,
      }),
    ]);
    setCategories(cats);
    setResult(prods);
    setError("");
  }, [categoryId, page, query, statusFilter]);

  const loadData = useCallback(() => {
    setRowRefreshError(null);
    rescanRecoveries();
    setReloadTick((t) => t + 1);
  }, [rescanRecoveries]);

  const refreshDetailSafe = useCallback(async (productId: string) => {
    try {
      const refreshed = await getProductDetail(productId);
      setDetail((cur) => (cur?.product.productId === productId ? refreshed : cur));
      setRowRefreshError(null);
    } catch (err) {
      setRowRefreshError(
        err instanceof Error ? err.message : "Không thể tải lại chi tiết sản phẩm sau khi lưu.",
      );
    }
  }, []);

  // D6-04A: Auto-lookup restored row recovery once
  useEffect(() => {
    if (
      !rowRecovery ||
      !rowRecovery.state.requestKey ||
      !isLockedStatus(rowRecovery.state.status) ||
      rowRecovery.state.status === "SUBMITTING" ||
      rowRecovery.state.status === "CORRUPTED_RECOVERY_LOCKED" ||
      rowRecovery.state.status === "PERMISSION_REVOKED_UNCERTAIN"
    ) {
      return;
    }
    const dedup = `${tenantId}:${userId}:${rowRecovery.operationType}:${rowRecovery.state.requestKey}`;
    if (autoLookedUpRowKeysRef.current.has(dedup)) {
      return;
    }
    autoLookedUpRowKeysRef.current.add(dedup);
    let mounted = true;
    const ctx = {
      tenantId,
      userId,
      operationType: rowRecovery.operationType,
      resourceScopeId: rowRecovery.scope,
    };
    void lookupProductOperation(rowRecovery.operationType, rowRecovery.state.requestKey)
      .then(async (lookup) => {
        if (!mounted) return;
        const next = onLookupResult(rowRecovery.state, lookup);
        inflightRecoveryStore.saveState(ctx, next);
        if (next.status === "RESOLVED_SUCCEEDED") {
          setRowRecovery(null);
          onNotify(`Thao tác ${lookup.resourceCode ?? ""} đã hoàn tất.`);
          loadData();
          if (detail?.product.productId === rowRecovery.productId) {
            await refreshDetailSafe(rowRecovery.productId);
          }
        } else if (next.status === "REJECTED_EDITABLE") {
          setRowRecovery(null);
          onNotify(next.errorMessage || "Thao tác bị từ chối dứt điểm.");
        } else {
          setRowRecovery({ ...rowRecovery, state: next });
        }
      })
      .catch(() => {
        // stay locked cleanly
      });
    return () => {
      mounted = false;
    };
  }, [detail?.product.productId, loadData, onNotify, refreshDetailSafe, rowRecovery, tenantId, userId]);

  useEffect(() => {
    let active = true;
    Promise.all([
      listCategories(),
      searchProducts({
        q: query,
        categoryId: categoryId || undefined,
        status: statusFilter,
        page,
        size: 20,
      }),
    ])
      .then(([cats, prods]) => {
        if (!active) return;
        setCategories(cats);
        setResult(prods);
        setError("");
      })
      .catch((err) => {
        if (!active) return;
        setError(err instanceof Error ? err.message : "Không tải được danh sách sản phẩm.");
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [query, categoryId, statusFilter, page, reloadTick]);

  async function handleExport() {
    if (!canExport || exporting) return;
    setExporting(true);
    try {
      const rows = await fetchProductExportRows({
        q: query,
        categoryId: categoryId || undefined,
        status: statusFilter,
      });
      await downloadExcel(
        "danh-muc-san-pham.xlsx",
        buildProductExportRows(rows),
        { sheetName: "San pham", moneyColumns: [5] },
      );
      onNotify(`Đã xuất ${rows.length} sản phẩm ra file Excel.`);
    } catch (err) {
      onNotify(err instanceof Error ? err.message : "Không thể xuất file Excel.");
    } finally {
      setExporting(false);
    }
  }

  async function openDetail(productId: string) {
    try {
      const data = await getProductDetail(productId);
      setDetail(data);
    } catch (err) {
      onNotify(err instanceof Error ? err.message : "Không tải được chi tiết sản phẩm.");
    }
  }

  function handleInitialStockOutcome(
    ctx: { tenantId: string; userId: string; operationType: string; resourceScopeId: string },
    baseState: SubmissionState,
    productId: string,
    skuLabel: string,
    status: InitialStockStatusView,
  ): "SUCCEEDED" | "INCOMPLETE" | "FAILED" {
    if (status.status === "SUCCEEDED") {
      inflightRecoveryStore.saveState(ctx, onSucceeded(baseState));
      setRowRecovery(null);
      onNotify(`Đã khởi tạo tồn ban đầu cho ${skuLabel}.`);
      return "SUCCEEDED";
    }
    if (status.status === "FAILED") {
      const rejected = onDefinitiveBusinessReject(
        baseState,
        status.lastError || "Khởi tạo tồn đầu thất bại dứt điểm.",
        "INITIAL_STOCK_FAILED",
      );
      inflightRecoveryStore.saveState(ctx, rejected);
      setRowRecovery(null);
      onNotify(rejected.errorMessage || "Khởi tạo tồn đầu thất bại dứt điểm.");
      return "FAILED";
    }
    const msg =
      status.lastError ||
      `Trạng thái khởi tạo tồn đầu hiện tại: ${initialStockLabel(status.status)}. Giữ nguyên khóa thao tác để thử lại hoặc kiểm tra lại.`;
    const locked = onUncertainOrTransientError(baseState, msg, "INITIAL_STOCK_PENDING");
    inflightRecoveryStore.saveState(ctx, locked);
    setRowRecovery({
      productId,
      operationType: "RETRY_INITIAL_STOCK",
      scope: ctx.resourceScopeId,
      state: locked,
    });
    onNotify(msg);
    return "INCOMPLETE";
  }

  async function handleStatusToggle(product: ProductView) {
    if (!canManage || busyProductId) return;
    const action: "discontinue" | "reactivate" =
      product.status === "DISCONTINUED" ? "reactivate" : "discontinue";
    const opType = "CHANGE_PRODUCT_STATUS" as const;
    const scope = `status-${product.productId}`;
    const ctx = { tenantId, userId, operationType: opType, resourceScopeId: scope };
    const canonicalPayload: StatusChangeCanonicalPayload = {
      action,
      productId: product.productId,
      expectedVersion: product.version,
    };

    const started = inflightRecoveryStore.startSubmission(
      ctx,
      canonicalPayload,
      `${action === "discontinue" ? "Ngừng bán" : "Bán lại"} ${product.sku}`,
    );
    if (!started.started || !started.state.requestKey) {
      setRowRecovery({
        productId: product.productId,
        operationType: opType,
        scope,
        state: started.state,
      });
      return;
    }

    setBusyProductId(product.productId);
    setRowRefreshError(null);
    let succeeded = false;
    try {
      const body = started.state.canonicalPayload as StatusChangeCanonicalPayload;
      await changeProductStatus(
        body.productId,
        body.action,
        body.expectedVersion,
        started.state.requestKey,
      );
      inflightRecoveryStore.saveState(ctx, onSucceeded(started.state));
      setRowRecovery(null);
      succeeded = true;
    } catch (err) {
      const next =
        err instanceof ApiError
          ? applyApiRejectionOutcome(started.state, err.rejectionClass, err.message, err.code, err.status)
          : applyApiRejectionOutcome(started.state, "TRANSIENT_OR_UNCERTAIN", "Lỗi kết nối khi đổi trạng thái.");
      inflightRecoveryStore.saveState(ctx, next);
      if (isLockedStatus(next.status)) {
        setRowRecovery({
          productId: product.productId,
          operationType: opType,
          scope,
          state: next,
        });
        if (next.requestKey && (next.status === "CONFLICT_LOCKED" || next.status === "UNCERTAIN_LOCKED")) {
          autoLookedUpRowKeysRef.current.add(`${tenantId}:${userId}:${opType}:${next.requestKey}`);
          try {
            const lookup = await lookupProductOperation(opType, next.requestKey);
            const reconciled = onLookupResult(next, lookup);
            inflightRecoveryStore.saveState(ctx, reconciled);
            if (reconciled.status === "RESOLVED_SUCCEEDED") {
              setRowRecovery(null);
              succeeded = true;
            } else if (reconciled.status === "REJECTED_EDITABLE") {
              setRowRecovery(null);
              onNotify(reconciled.errorMessage || "Thao tác bị từ chối.");
            } else {
              setRowRecovery({
                productId: product.productId,
                operationType: opType,
                scope,
                state: reconciled,
              });
            }
          } catch {
            // keep locked
          }
        }
      } else {
        onNotify(next.errorMessage || "Không thể thay đổi trạng thái sản phẩm.");
      }
    } finally {
      setBusyProductId(null);
    }

    if (succeeded) {
      onNotify(
        action === "discontinue"
          ? `Đã chuyển "${product.productName}" sang Ngừng kinh doanh.`
          : `Đã kích hoạt bán lại "${product.productName}".`,
      );
      loadData();
      if (detail?.product.productId === product.productId) {
        await refreshDetailSafe(product.productId);
      }
    }
  }

  async function handleRetryInitialStock(product: ProductView) {
    if (busyProductId) return;
    const allowed =
      product.initialStockIntentType === "ZERO_BALANCE_INIT" ? canManage : canStockIn;
    if (!allowed) return;
    const opType = "RETRY_INITIAL_STOCK";
    const scope = `retry-init-${product.productId}`;
    const ctx = { tenantId, userId, operationType: opType, resourceScopeId: scope };

    const started = inflightRecoveryStore.startSubmission(
      ctx,
      { productId: product.productId },
      `Thử lại tồn đầu ${product.sku}`,
    );
    if (!started.started || !started.state.requestKey) {
      setRowRecovery({
        productId: product.productId,
        operationType: opType,
        scope,
        state: started.state,
      });
      return;
    }

    setBusyProductId(product.productId);
    setRowRefreshError(null);
    let shouldRefresh = false;
    try {
      const status = await retryInitialStock(product.productId, started.state.requestKey);
      handleInitialStockOutcome(ctx, started.state, product.productId, product.sku, status);
      shouldRefresh = true;
    } catch (err) {
      const next =
        err instanceof ApiError
          ? applyApiRejectionOutcome(started.state, err.rejectionClass, err.message, err.code, err.status)
          : applyApiRejectionOutcome(started.state, "TRANSIENT_OR_UNCERTAIN", "Lỗi kết nối khi thử lại tồn đầu.");
      inflightRecoveryStore.saveState(ctx, next);
      if (isLockedStatus(next.status)) {
        setRowRecovery({
          productId: product.productId,
          operationType: opType,
          scope,
          state: next,
        });
        if (next.requestKey && (next.status === "CONFLICT_LOCKED" || next.status === "UNCERTAIN_LOCKED")) {
          autoLookedUpRowKeysRef.current.add(`${tenantId}:${userId}:${opType}:${next.requestKey}`);
          try {
            const lookup = await lookupProductOperation(opType, next.requestKey);
            const reconciled = onLookupResult(next, lookup);
            inflightRecoveryStore.saveState(ctx, reconciled);
            if (reconciled.status === "RESOLVED_SUCCEEDED") {
              setRowRecovery(null);
              shouldRefresh = true;
              onNotify(`Đã khởi tạo tồn ban đầu cho ${product.sku}.`);
            } else if (reconciled.status === "REJECTED_EDITABLE") {
              setRowRecovery(null);
              onNotify(reconciled.errorMessage || "Thử lại tồn đầu bị từ chối.");
            } else {
              setRowRecovery({
                productId: product.productId,
                operationType: opType,
                scope,
                state: reconciled,
              });
            }
          } catch {
            // keep locked
          }
        }
      } else {
        onNotify(next.errorMessage || "Không thể thử lại khởi tạo tồn ban đầu.");
      }
    } finally {
      setBusyProductId(null);
    }

    if (shouldRefresh) {
      loadData();
      if (detail?.product.productId === product.productId) {
        await refreshDetailSafe(product.productId);
      }
    }
  }

  async function handleCheckRowRecovery() {
    if (!rowRecovery || !rowRecovery.state.requestKey || busyProductId) return;
    setBusyProductId(rowRecovery.productId || "recovery");
    let succeeded = false;
    try {
      const lookup = await lookupProductOperation(
        rowRecovery.operationType,
        rowRecovery.state.requestKey,
      );
      const next = onLookupResult(rowRecovery.state, lookup);
      const ctx = {
        tenantId,
        userId,
        operationType: rowRecovery.operationType,
        resourceScopeId: rowRecovery.scope,
      };
      inflightRecoveryStore.saveState(ctx, next);
      if (next.status === "RESOLVED_SUCCEEDED") {
        setRowRecovery(null);
        onNotify(`Thao tác ${lookup.resourceCode ?? ""} đã hoàn tất.`);
        succeeded = true;
      } else if (next.status === "REJECTED_EDITABLE") {
        setRowRecovery(null);
        onNotify(next.errorMessage || "Thao tác bị từ chối dứt điểm.");
      } else {
        setRowRecovery({ ...rowRecovery, state: next });
      }
    } catch (err) {
      onNotify(err instanceof Error ? err.message : "Chưa kiểm tra được kết quả.");
    } finally {
      setBusyProductId(null);
    }

    if (succeeded) {
      loadData();
      if (detail?.product.productId === rowRecovery.productId) {
        await refreshDetailSafe(rowRecovery.productId);
      }
    }
  }

  async function handleRetryRowRecovery() {
    if (
      !rowRecovery ||
      rowRecovery.state.status !== "UNCERTAIN_LOCKED" ||
      !rowRecovery.state.requestKey ||
      rowRecovery.state.canonicalPayload === null ||
      busyProductId
    ) {
      return;
    }
    const ctx = {
      tenantId,
      userId,
      operationType: rowRecovery.operationType,
      resourceScopeId: rowRecovery.scope,
    };
    const retrying = retryUnchangedSubmit(rowRecovery.state);
    inflightRecoveryStore.saveState(ctx, retrying);
    setBusyProductId(rowRecovery.productId || "recovery");
    setRowRefreshError(null);
    let shouldRefresh = false;
    try {
      if (rowRecovery.operationType === "RETRY_INITIAL_STOCK") {
        const body = retrying.canonicalPayload as { productId: string };
        const targetId = body.productId || rowRecovery.productId;
        const status = await retryInitialStock(targetId, retrying.requestKey!);
        handleInitialStockOutcome(
          ctx,
          retrying,
          targetId,
          result.items.find((p) => p.productId === targetId)?.sku || targetId,
          status,
        );
        shouldRefresh = true;
      } else {
        const body = retrying.canonicalPayload as StatusChangeCanonicalPayload;
        await changeProductStatus(
          body.productId,
          body.action,
          body.expectedVersion,
          retrying.requestKey!,
        );
        inflightRecoveryStore.saveState(ctx, onSucceeded(retrying));
        setRowRecovery(null);
        onNotify("Đã hoàn tất thao tác khi thử lại đúng lệnh cũ.");
        shouldRefresh = true;
      }
    } catch (err) {
      const next =
        err instanceof ApiError
          ? applyApiRejectionOutcome(retrying, err.rejectionClass, err.message, err.code, err.status)
          : applyApiRejectionOutcome(retrying, "TRANSIENT_OR_UNCERTAIN", "Thử lại chưa thành công.");
      inflightRecoveryStore.saveState(ctx, next);
      setRowRecovery(next.status === "REJECTED_EDITABLE" ? null : { ...rowRecovery, state: next });
      onNotify(next.errorMessage || "Thử lại chưa thành công.");
    } finally {
      setBusyProductId(null);
    }

    if (shouldRefresh) {
      loadData();
      if (detail?.product.productId === rowRecovery.productId) {
        await refreshDetailSafe(rowRecovery.productId);
      }
    }
  }

  return (
    <div className="stack">
      <PageHeading
        title="Danh mục & Sản phẩm"
        description="Quản lý SKU, mã vạch, đơn vị tính, giá bán VND và trạng thái khởi tạo tồn ban đầu."
        actions={
          <>
            <Button variant="secondary" onClick={() => setShowCategories(true)}>
              Danh mục ({categories.length})
            </Button>
            {canExport && (
              <Button
                variant="secondary"
                disabled={exporting || result.totalElements === 0}
                onClick={() => void handleExport()}
              >
                {exporting ? "Đang xuất..." : "Xuất Excel"}
              </Button>
            )}
            {canManage && (
              <Button onClick={() => setFormState({ mode: "create" })}>
                + Thêm sản phẩm
              </Button>
            )}
          </>
        }
      />

      <PendingOperationsPanel
        key={`prod-pending-${pendingOpsTick}`}
        entries={pendingModalOps}
        permissions={permissions}
        isOwner={permissions.includes("product.manage")}
        onEntriesChanged={rescanRecoveries}
        onRefreshData={refreshCatalogAsync}
        onNotify={onNotify}
        extraActions={
          <div className="row wrap" style={{ gap: 8 }}>
            {pendingModalOps.some((o) => o.ctx.operationType === "CREATE_PRODUCT") && (
              <Button variant="secondary" onClick={() => setFormState({ mode: "create" })}>
                Mở đối chiếu tạo SP
              </Button>
            )}
            {pendingModalOps.some(
              (o) =>
                o.ctx.operationType === "CREATE_CATEGORY" ||
                o.ctx.operationType === "UPDATE_CATEGORY",
            ) && (
              <Button variant="secondary" onClick={() => setShowCategories(true)}>
                Mở đối chiếu danh mục
              </Button>
            )}
          </div>
        }
      />

      {(rowRecovery || rowRefreshError) && (
        <RecoveryBanner
          state={
            rowRecovery?.state ?? {
              status: "RESOLVED_SUCCEEDED",
              requestKey: null,
              canonicalPayload: null,
              payloadHash: null,
              summaryLabel: null,
              errorMessage: null,
              errorCode: null,
              lastLookupStatus: "SUCCEEDED",
            }
          }
          refreshError={rowRefreshError}
          busy={Boolean(rowRecovery && busyProductId === (rowRecovery.productId || "recovery"))}
          onCheckStatus={() => void handleCheckRowRecovery()}
          onRetryUnchanged={() => void handleRetryRowRecovery()}
          onVerifyReentered={() => {
            if (!rowRecovery) return;
            const ctx = {
              tenantId,
              userId,
              operationType: rowRecovery.operationType,
              resourceScopeId: rowRecovery.scope,
            };
            if (rowRecovery.operationType === "RETRY_INITIAL_STOCK") {
              const verified = verifyReenteredPayloadForMissingRecovery(rowRecovery.state, {
                productId: rowRecovery.productId,
              });
              inflightRecoveryStore.saveState(ctx, verified);
              setRowRecovery({ ...rowRecovery, state: verified });
            } else {
              const targetProduct = result.items.find((p) => p.productId === rowRecovery.productId);
              if (targetProduct) {
                const candidate: StatusChangeCanonicalPayload = {
                  action: targetProduct.status === "DISCONTINUED" ? "reactivate" : "discontinue",
                  productId: targetProduct.productId,
                  expectedVersion: targetProduct.version,
                };
                const verified = verifyReenteredPayloadForMissingRecovery(rowRecovery.state, candidate);
                inflightRecoveryStore.saveState(ctx, verified);
                setRowRecovery({ ...rowRecovery, state: verified });
              }
            }
          }}
          onRetryRefresh={() => {
            loadData();
            if (detail) void refreshDetailSafe(detail.product.productId);
          }}
        />
      )}

      <section className="panel">
        <div className="panel-toolbar wrap">
          <SearchInput
            value={query}
            onChange={(val) => {
              setPage(0);
              setQuery(val);
            }}
            placeholder="Tìm theo tên sản phẩm, SKU, mã vạch..."
          />
          <select
            aria-label="Lọc theo danh mục"
            value={categoryId}
            onChange={(e) => {
              setPage(0);
              setCategoryId(e.target.value);
            }}
          >
            <option value="">Tất cả danh mục</option>
            {categories.map((c) => (
              <option key={c.categoryId} value={c.categoryId}>
                {c.categoryName}
              </option>
            ))}
          </select>
          <select
            aria-label="Lọc theo trạng thái sản phẩm"
            value={statusFilter}
            onChange={(e) => {
              setPage(0);
              setStatusFilter(e.target.value as ProductStatus | "");
            }}
          >
            <option value="">Tất cả trạng thái</option>
            <option value="ACTIVE">Đang bán</option>
            <option value="INACTIVE">Tạm ẩn</option>
            <option value="DISCONTINUED">Ngừng kinh doanh</option>
          </select>
          <Button variant="secondary" onClick={() => void loadData()}>
            Làm mới
          </Button>
        </div>

        {error ? (
          <div className="panel-body row between wrap" style={{ gap: 8 }}>
            <p className="form-error" role="alert" style={{ margin: 0 }}>
              {error}
            </p>
            <Button variant="secondary" onClick={() => void loadData()}>
              Thử lại
            </Button>
          </div>
        ) : loading ? (
          <div className="panel-body muted">Đang tải danh sách sản phẩm...</div>
        ) : result.items.length === 0 ? (
          <EmptyState text="Không tìm thấy sản phẩm phù hợp." />
        ) : (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>SKU / Mã vạch</th>
                  <th>Tên sản phẩm</th>
                  <th>Danh mục</th>
                  <th>Đơn vị</th>
                  <th>Giá bán</th>
                  <th>Trạng thái</th>
                  <th>Tồn ban đầu</th>
                  <th>Thao tác</th>
                </tr>
              </thead>
              <tbody>
                {result.items.map((item) => {
                  const hasIntent =
                    item.initialStockIntentType !== null &&
                    item.initialStockStatus !== null &&
                    item.initialQuantity !== null;
                  const canRetry =
                    hasIntent &&
                    item.initialStockStatus !== "SUCCEEDED" &&
                    (item.initialStockIntentType === "ZERO_BALANCE_INIT"
                      ? canManage
                      : canStockIn);
                  return (
                    <tr key={item.productId}>
                      <td>
                        <strong>{item.sku}</strong>
                        <br />
                        <span className="subtle">
                          {item.barcode ? item.barcode : "Không có mã vạch"}
                        </span>
                      </td>
                      <td>
                        <strong>{item.productName}</strong>
                      </td>
                      <td>{item.categoryName || "—"}</td>
                      <td>{unitLabel(item.unitCode)}</td>
                      <td>{formatMoney(item.sellingPrice)}</td>
                      <td>
                        <Badge
                          tone={
                            item.status === "ACTIVE"
                              ? "green"
                              : item.status === "DISCONTINUED"
                                ? "red"
                                : "gray"
                          }
                        >
                          {statusLabelVi(item.status)}
                        </Badge>
                      </td>
                      <td>
                        {hasIntent ? (
                          <div className="row wrap" style={{ gap: 6 }}>
                            <Badge
                              tone={
                                item.initialStockStatus === "SUCCEEDED"
                                  ? "green"
                                  : item.initialStockStatus === "FAILED"
                                    ? "red"
                                    : "amber"
                              }
                            >
                              {initialStockLabel(item.initialStockStatus)}
                            </Badge>
                            {canRetry && (
                              <button
                                type="button"
                                className="text-link"
                                disabled={
                                  busyProductId === item.productId ||
                                  (rowRecovery?.productId === item.productId &&
                                    rowRecovery.operationType === "RETRY_INITIAL_STOCK" &&
                                    isLockedStatus(rowRecovery.state.status))
                                }
                                onClick={() => void handleRetryInitialStock(item)}
                              >
                                Thử lại
                              </button>
                            )}
                          </div>
                        ) : (
                          <Badge tone="gray">Không có (SP cũ)</Badge>
                        )}
                        {hasIntent && item.initialStockStatus !== "SUCCEEDED" && item.initialStockLastError && (
                          <div className="subtle" style={{ color: "#b91c1c" }}>
                            {item.initialStockLastError}
                          </div>
                        )}
                      </td>
                      <td>
                        <div className="table-actions">
                          <button type="button" onClick={() => void openDetail(item.productId)}>
                            Chi tiết
                          </button>
                          {canManage && (
                            <>
                              <button
                                type="button"
                                onClick={() => setFormState({ mode: "edit", product: item })}
                              >
                                Sửa
                              </button>
                              <button
                                type="button"
                                disabled={
                                  busyProductId === item.productId ||
                                  (rowRecovery?.productId === item.productId &&
                                    rowRecovery.operationType === "CHANGE_PRODUCT_STATUS" &&
                                    isLockedStatus(rowRecovery.state.status))
                                }
                                onClick={() => void handleStatusToggle(item)}
                              >
                                {item.status === "DISCONTINUED" ? "Bán lại" : "Ngừng bán"}
                              </button>
                            </>
                          )}
                        </div>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}

        {result.totalPages > 1 && (
          <div className="pagination">
            <span>
              Trang {result.page + 1} / {result.totalPages} · Tổng {result.totalElements} sản phẩm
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
                disabled={page + 1 >= result.totalPages}
                onClick={() => setPage((p) => p + 1)}
              >
                Sau
              </Button>
            </div>
          </div>
        )}
      </section>

      {showCategories && (
        <CategoryManagerModal
          tenantId={tenantId}
          userId={userId}
          categories={categories}
          canManage={canManage}
          onClose={() => setShowCategories(false)}
          onChanged={loadData}
          onNotify={onNotify}
        />
      )}

      {formState && (
        <ProductFormModal
          tenantId={tenantId}
          userId={userId}
          mode={formState.mode}
          product={formState.mode === "edit" ? formState.product : undefined}
          categories={categories}
          permissions={permissions}
          onClose={() => setFormState(null)}
          onSaved={loadData}
          onNotify={onNotify}
        />
      )}

      {detail && (
        <Modal
          title={`Chi tiết ${detail.product.sku}`}
          onClose={() => setDetail(null)}
          wide
        >
          <div className="stack">
            <dl className="detail-grid">
              <div>
                <dt>Tên sản phẩm</dt>
                <dd>{detail.product.productName}</dd>
              </div>
              <div>
                <dt>Mã vạch</dt>
                <dd>{detail.product.barcode || "—"}</dd>
              </div>
              <div>
                <dt>Đơn vị tính</dt>
                <dd>
                  {unitLabel(detail.product.unitCode)} ({detail.product.quantityScale} chữ số thập phân)
                </dd>
              </div>
              <div>
                <dt>Giá bán</dt>
                <dd>{formatMoney(detail.product.sellingPrice)}</dd>
              </div>
              <div>
                <dt>Trạng thái kinh doanh</dt>
                <dd>{statusLabelVi(detail.product.status)}</dd>
              </div>
              <div>
                <dt>Khởi tạo tồn đầu</dt>
                <dd>
                  {detail.product.initialStockIntentType !== null &&
                  detail.product.initialStockStatus !== null &&
                  detail.product.initialQuantity !== null ? (
                    <div className="row wrap" style={{ gap: 8 }}>
                      <span>
                        {detail.product.initialQuantity} {unitLabel(detail.product.unitCode)} ·{" "}
                        {initialStockLabel(detail.product.initialStockStatus)}
                      </span>
                      {detail.product.initialStockStatus !== "SUCCEEDED" &&
                        (detail.product.initialStockIntentType === "ZERO_BALANCE_INIT"
                          ? canManage
                          : canStockIn) && (
                          <Button
                            type="button"
                            variant="secondary"
                            disabled={
                              busyProductId === detail.product.productId ||
                              (rowRecovery?.productId === detail.product.productId &&
                                rowRecovery.operationType === "RETRY_INITIAL_STOCK" &&
                                isLockedStatus(rowRecovery.state.status))
                            }
                            onClick={() => void handleRetryInitialStock(detail.product)}
                          >
                            {busyProductId === detail.product.productId
                              ? "Đang thử lại..."
                              : "Thử lại tồn đầu"}
                          </Button>
                        )}
                    </div>
                  ) : (
                    <span>Không áp dụng (sản phẩm tạo trước Product 002)</span>
                  )}
                  {detail.product.initialStockLastError && (
                    <div className="field-error" style={{ marginTop: 4 }}>
                      {detail.product.initialStockLastError}
                    </div>
                  )}
                </dd>
              </div>
            </dl>
            <h3>Lịch sử thay đổi gần đây</h3>
            {detail.recentChanges.length === 0 ? (
              <p className="muted">Chưa có lịch sử thay đổi.</p>
            ) : (
              <div className="stack" style={{ gap: 10 }}>
                {detail.recentChanges.map((ch) => (
                  <div className="history-entry" key={ch.logId}>
                    <div className="row between">
                      <strong>{productActionLabel(ch.action)}</strong>
                      <span className="subtle">
                        {new Date(ch.occurredAt).toLocaleString("vi-VN")}
                      </span>
                    </div>
                    {ch.afterData && (
                      <div className="subtle" style={{ marginTop: 4 }}>
                        Sau: {productSnapshotLabel(ch.afterData)}
                      </div>
                    )}
                  </div>
                ))}
              </div>
            )}
          </div>
        </Modal>
      )}
    </div>
  );
}
