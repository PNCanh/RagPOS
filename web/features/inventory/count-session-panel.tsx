"use client";
import { unitLabel } from "@/features/products/validation";
import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Field, Modal, SearchInput } from "@/components/ui";
import { searchProducts, getProductDetail } from "@/features/products/api";
import {
  cancelCountSession,
  extendCountSession,
  getActiveCountSession,
  openCountSession,
  previewCountSession,
  submitCountSession,
} from "@/features/inventory/count-api";
import { lookupInventoryOperation, listBalances, getBalanceDetail } from "@/features/inventory/api";
import {
  buildExtendRequestKey,
  canExtendSession,
  DISCREPANCY_REASONS,
  formatRemainingDuration,
  getRemainingSeconds,
  isSessionExpiredErrorCode,
  mapStockCountErrorMessage,
  normalizeCountQuantityInput,
  validateCountReason,
} from "@/features/inventory/count-helpers";
import { ApiError } from "@/lib/api-client";
import { RecoveryBanner } from "@/lib/recovery-banner";
import {
  inflightRecoveryStore,
  type ActiveRecoveryEntry,
} from "@/lib/submission-guard";
import { useOperationSubmission } from "@/lib/use-operation-recovery";
import type {
  CountPreviewResult,
  CountSessionView,
  CountSubmissionResult,
  DiscrepancyReasonCode,
} from "@/types/product-inventory";

export interface SelectedCountProduct {
  productId: string;
  sku: string;
  productName: string;
  unitCode: string;
  quantityScale: number;
}

export interface RecountTarget {
  adjustmentId: string;
  countId: string;
  productId: string;
  sku: string | null;
  productName: string | null;
  unitCode: string | null;
  quantityScale: number | null;
  sourceIncidentId?: string | null;
}

type ProductMetaStatus = "idle" | "loading" | "ready" | "error";

function formatSignedNumber(value: number): string {
  return value > 0 ? `+${value}` : String(value);
}

function extractRecoveredSessionId(
  entries: ActiveRecoveryEntry[],
  opType: "SUBMIT_COUNT" | "EXTEND_COUNT_SESSION" | "CANCEL_COUNT_SESSION",
  prefix: string,
): string | null {
  const match = entries.find(
    (e) =>
      e.ctx.operationType === opType &&
      typeof e.ctx.resourceScopeId === "string" &&
      e.ctx.resourceScopeId.startsWith(prefix),
  );
  if (!match?.ctx.resourceScopeId) return null;
  const sid = match.ctx.resourceScopeId.slice(prefix.length).trim();
  return sid || null;
}

export function CountSessionPanel({
  tenantId,
  userId,
  canCount,
  useBalanceCatalog = false,
  initialProduct = null,
  recountTarget = null,
  sourceIncidentId = null,
  onClearRecountTarget,
  onSessionChanged,
  onCompletedViewHistory,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  canCount: boolean;
  useBalanceCatalog?: boolean;
  initialProduct?: SelectedCountProduct | null;
  recountTarget?: RecountTarget | null;
  sourceIncidentId?: string | null;
  onClearRecountTarget?: () => void;
  onSessionChanged: (activeSession: CountSessionView | null) => void;
  onCompletedViewHistory?: () => void;
  onNotify: (msg: string) => void;
}) {
  const [loadingSession, setLoadingSession] = useState(true);
  const [session, setSession] = useState<CountSessionView | null>(null);
  const [sessionProduct, setSessionProduct] = useState<SelectedCountProduct | null>(
    initialProduct,
  );
  const [productMetaStatus, setProductMetaStatus] = useState<ProductMetaStatus>(
    initialProduct ? "ready" : "idle",
  );
  const [productMetaError, setProductMetaError] = useState("");
  const [sessionLoadError, setSessionLoadError] = useState("");
  const [sessionEndedNotice, setSessionEndedNotice] = useState("");
  const [serverExpiredLocked, setServerExpiredLocked] = useState(false);
  const [clockOffsetMs, setClockOffsetMs] = useState(0);
  const [expirySyncFailed, setExpirySyncFailed] = useState(false);
  const [completedResult, setCompletedResult] = useState<CountSubmissionResult | null>(null);

  // Product picker state when no active session
  const [productQuery, setProductQuery] = useState("");
  const [catalogProducts, setCatalogProducts] = useState<SelectedCountProduct[]>([]);
  const [loadingProducts, setLoadingProducts] = useState(false);
  const [catalogError, setCatalogError] = useState("");
  const [pickedProduct, setPickedProduct] = useState<SelectedCountProduct | null>(
    initialProduct,
  );

  // Counting form state
  const [actualInput, setActualInput] = useState("");
  const [inputError, setInputError] = useState("");
  const [preview, setPreview] = useState<CountPreviewResult | null>(null);
  const [previewBound, setPreviewBound] = useState<{
    sessionId: string;
    productId: string;
    actualQuantity: number;
  } | null>(null);
  const [previewLoading, setPreviewLoading] = useState(false);
  const [previewError, setPreviewError] = useState("");
  const [reasonCode, setReasonCode] = useState<DiscrepancyReasonCode | "">("");
  const [note, setNote] = useState("");
  const [reasonError, setReasonError] = useState("");
  const [actionError, setActionError] = useState("");
  const [nowMs, setNowMs] = useState(() => Date.now());

  // Cancel confirmation modal
  const [cancelOpen, setCancelOpen] = useState(false);
  const [cancelReason, setCancelReason] = useState("");
  const [cancelError, setCancelError] = useState("");

  // Monotonic sequence & abort controller to guard stale out-of-order preview/metadata responses (D11-01)
  const previewSeqRef = useRef(0);
  const previewAbortRef = useRef<AbortController | null>(null);
  const metaSeqRef = useRef(0);
  const currentSessionRef = useRef<{ sessionId: string; productId: string } | null>(null);
  const clockOffsetRef = useRef(0);
  const syncCooldownUntilRef = useRef(0);
  const expirySyncKeyRef = useRef<string | null>(null);
  const lastActiveTickRef = useRef(0);
  const onSessionChangedRef = useRef(onSessionChanged);
  const pickedProductRef = useRef(pickedProduct ?? initialProduct);
  const recountTargetRef = useRef(recountTarget);
  const effectivePickedProduct = pickedProduct ?? initialProduct;
  const currentScale = sessionProduct?.quantityScale ?? null;

  useEffect(() => {
    onSessionChangedRef.current = onSessionChanged;
    pickedProductRef.current = effectivePickedProduct;
    recountTargetRef.current = recountTarget;
  });

  const activeRecoveries = useMemo(
    () => inflightRecoveryStore.listActiveForUser(tenantId, userId),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [tenantId, userId, session, completedResult],
  );

  const effectiveExtendSessionId =
    session?.sessionId ??
    extractRecoveredSessionId(activeRecoveries, "EXTEND_COUNT_SESSION", "extend-");
  const effectiveCancelSessionId =
    session?.sessionId ??
    extractRecoveredSessionId(activeRecoveries, "CANCEL_COUNT_SESSION", "cancel-");
  const effectiveSubmitSessionId =
    session?.sessionId ??
    extractRecoveredSessionId(activeRecoveries, "SUBMIT_COUNT", "submit-");

  const resetCountInputs = useCallback(() => {
    previewSeqRef.current += 1;
    previewAbortRef.current?.abort();
    previewAbortRef.current = null;
    setActualInput("");
    setInputError("");
    setPreview(null);
    setPreviewBound(null);
    setPreviewLoading(false);
    setPreviewError("");
    setReasonCode("");
    setNote("");
    setReasonError("");
    setActionError("");
    setServerExpiredLocked(false);
    setExpirySyncFailed(false);
    setCancelOpen(false);
    setCancelReason("");
    setCancelError("");
    expirySyncKeyRef.current = null;
  }, []);

  const resolveSessionProduct = useCallback(async (pid: string, expectedSessionId: string) => {
    const seq = ++metaSeqRef.current;
    const picked = pickedProductRef.current;
    if (picked?.productId === pid && picked.unitCode && typeof picked.quantityScale === "number") {
      if (seq === metaSeqRef.current && currentSessionRef.current?.sessionId === expectedSessionId) {
        setSessionProduct(picked);
        setProductMetaStatus("ready");
        setProductMetaError("");
      }
      return;
    }
    const rec = recountTargetRef.current;
    if (
      rec?.productId === pid &&
      rec.sku &&
      rec.productName &&
      rec.unitCode &&
      typeof rec.quantityScale === "number"
    ) {
      if (seq === metaSeqRef.current && currentSessionRef.current?.sessionId === expectedSessionId) {
        setSessionProduct({
          productId: rec.productId,
          sku: rec.sku,
          productName: rec.productName,
          unitCode: rec.unitCode,
          quantityScale: rec.quantityScale,
        });
        setProductMetaStatus("ready");
        setProductMetaError("");
      }
      return;
    }
    setSessionProduct(null);
    setProductMetaStatus("loading");
    setProductMetaError("");
    try {
      const detail = useBalanceCatalog ? {product: await getBalanceDetail(pid)} : await getProductDetail(pid);
      if (seq !== metaSeqRef.current || currentSessionRef.current?.sessionId !== expectedSessionId) {
        return;
      }
      setSessionProduct({
        productId: detail.product.productId,
        sku: detail.product.sku,
        productName: detail.product.productName,
        unitCode: detail.product.unitCode,
        quantityScale: detail.product.quantityScale,
      });
      setProductMetaStatus("ready");
      setProductMetaError("");
    } catch {
      if (seq !== metaSeqRef.current || currentSessionRef.current?.sessionId !== expectedSessionId) {
        return;
      }
      setSessionProduct(null);
      setProductMetaStatus("error");
      setProductMetaError(
        "Không tải được đơn vị tính và quy tắc làm tròn sản phẩm. Vui lòng thử lại; phiên kiểm kê vẫn được giữ nguyên.",
      );
    }
  }, [useBalanceCatalog]);

  const applyServerActiveSession = useCallback(
    async (
      nextSession: CountSessionView | null,
      serverNowIso?: string | null,
      options?: { fromExpiryBoundary?: boolean; justEndedLocally?: boolean },
    ) => {
      if (serverNowIso) {
        const parsedServer = Date.parse(serverNowIso);
        if (Number.isFinite(parsedServer)) {
          const offset = parsedServer - Date.now();
          clockOffsetRef.current = offset;
          setClockOffsetMs(offset);
          setNowMs(Date.now());
        }
      }
      const prevSessionId = currentSessionRef.current?.sessionId ?? null;
      const nextSessionId = nextSession?.sessionId ?? null;
      const sessionChanged = prevSessionId !== nextSessionId;

      currentSessionRef.current = nextSession
        ? { sessionId: nextSession.sessionId, productId: nextSession.productId }
        : null;

      if (sessionChanged) {
        metaSeqRef.current += 1;
        resetCountInputs();
      } else if (nextSession && nextSession.status === "OPEN" && !options?.fromExpiryBoundary) {
        // Explicit sync/load (not expiry boundary): unlock local expiry lock only when server remaining > 0
        setExpirySyncFailed(false);
        const effNow = Date.now() + clockOffsetRef.current;
        if (getRemainingSeconds(nextSession.expiresAt, effNow) > 0) {
          setServerExpiredLocked(false);
          expirySyncKeyRef.current = null;
        }
      }

      setSessionLoadError("");
      setSession(nextSession);
      onSessionChangedRef.current(nextSession);

      if (nextSession) {
        setSessionEndedNotice("");
        if (sessionChanged || !sessionProduct || sessionProduct.productId !== nextSession.productId) {
          void resolveSessionProduct(nextSession.productId, nextSession.sessionId);
        }
      } else {
        metaSeqRef.current += 1;
        setSessionProduct(null);
        setProductMetaStatus("idle");
        setProductMetaError("");
        if (options?.fromExpiryBoundary && !options?.justEndedLocally) {
          setSessionEndedNotice(
            "Phiên kiểm kê đã hết hạn hoặc đã đóng trên máy chủ. Bạn có thể mở phiên kiểm kê mới.",
          );
        }
      }
    },
    [resetCountInputs, resolveSessionProduct, sessionProduct],
  );

  const loadActiveSession = useCallback(
    async (fromExpiryBoundary = false) => {
      if (!canCount) {
        currentSessionRef.current = null;
        setSession(null);
        onSessionChangedRef.current(null);
        setLoadingSession(false);
        return;
      }
      if (!fromExpiryBoundary) {
        setLoadingSession(true);
      }
      try {
        const res = await getActiveCountSession();
        setExpirySyncFailed(false);
        syncCooldownUntilRef.current = Date.now() + 1500;
        await applyServerActiveSession(res.activeSession, res.serverNow ?? null, {
          fromExpiryBoundary,
        });
      } catch (err) {
        if (fromExpiryBoundary) {
          setExpirySyncFailed(true);
          syncCooldownUntilRef.current = Date.now() + 5000;
        } else {
          setSessionLoadError(
            err instanceof ApiError
              ? mapStockCountErrorMessage(err.code, err.message)
              : "Không tải được phiên kiểm kê hiện tại.",
          );
        }
      } finally {
        setLoadingSession(false);
      }
    },
    [applyServerActiveSession, canCount],
  );

  useEffect(() => {
    let cancelled = false;
    void Promise.resolve().then(() => {
      if (!cancelled) {
        void loadActiveSession(false);
      }
    });
    return () => {
      cancelled = true;
    };
    // Intentionally load only on mount or permission change
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [canCount]);

  // Search products when no active session
  useEffect(() => {
    if (!canCount || session || recountTarget || completedResult) return;
    let active = true;
    const query = { q: productQuery, page: 0, size: 12 };
    const search = useBalanceCatalog
      ? listBalances(query)
      : searchProducts({ ...query, status: "ACTIVE" });
    search
      .then((res) => {
        if (!active) return;
        // Keep blind count state free of on-hand and reserved quantities.
        setCatalogProducts(res.items.map(({productId, sku, productName, unitCode, quantityScale}) =>
          ({productId, sku, productName, unitCode, quantityScale})));
        setCatalogError("");
      })
      .catch((err) => {
        if (!active) return;
        setCatalogError(err instanceof Error ? err.message : "Không tải được danh sách sản phẩm.");
      })
      .finally(() => {
        if (active) setLoadingProducts(false);
      });
    return () => {
      active = false;
    };
  }, [canCount, session, recountTarget, completedResult, productQuery, useBalanceCatalog]);

  // Wall-clock 1s ticker & focus/visibility sync while session is OPEN (D11-02)
  useEffect(() => {
    if (!session || session.status !== "OPEN") return;
    if (lastActiveTickRef.current === 0) {
      lastActiveTickRef.current = Date.now();
    }
    const tickAndSync = () => {
      const now = Date.now();
      const sleptMs = lastActiveTickRef.current > 0 ? now - lastActiveTickRef.current : 0;
      lastActiveTickRef.current = now;
      setNowMs(now);
      const effectiveNow = now + clockOffsetRef.current;
      const boundaryKey = `${session.sessionId}|${session.expiresAt}`;
      if (getRemainingSeconds(session.expiresAt, effectiveNow) === 0) {
        if (expirySyncKeyRef.current !== boundaryKey && now >= syncCooldownUntilRef.current) {
          expirySyncKeyRef.current = boundaryKey;
          syncCooldownUntilRef.current = now + 2000;
          void loadActiveSession(true);
        }
      } else if (sleptMs > 10_000 && now >= syncCooldownUntilRef.current) {
        syncCooldownUntilRef.current = now + 2000;
        void loadActiveSession(true);
      }
    };
    const id = setInterval(tickAndSync, 1000);
    const onFocusOrVisible = () => {
      if (typeof document === "undefined" || document.visibilityState === "visible") {
        tickAndSync();
      }
    };
    window.addEventListener("focus", onFocusOrVisible);
    document.addEventListener("visibilitychange", onFocusOrVisible);
    return () => {
      clearInterval(id);
      window.removeEventListener("focus", onFocusOrVisible);
      document.removeEventListener("visibilitychange", onFocusOrVisible);
    };
  }, [session, loadActiveSession]);

  const openSub = useOperationSubmission<CountSessionView>({
    tenantId,
    userId,
    operationType: "OPEN_COUNT_SESSION",
    resourceScopeId: "open-count",
    isAuthorized: canCount,
    lookupFn: lookupInventoryOperation,
    onSuccess: async (opened) => {
      setCompletedResult(null);
      await applyServerActiveSession(opened, null);
      onClearRecountTarget?.();
      if (opened.resumedExisting) {
        onNotify("Đã khôi phục phiên kiểm kê đang mở cho sản phẩm này.");
      } else {
        onNotify("Đã mở phiên kiểm kê mù.");
      }
      await loadActiveSession();
    },
    onLookupSucceeded: async () => {
      setCompletedResult(null);
      resetCountInputs();
      onClearRecountTarget?.();
      onNotify("Phiên kiểm kê trước đó đã được mở trên máy chủ.");
      await loadActiveSession();
    },
  });

  const extendSub = useOperationSubmission<CountSessionView>({
    tenantId,
    userId,
    operationType: "EXTEND_COUNT_SESSION",
    resourceScopeId: effectiveExtendSessionId ? `extend-${effectiveExtendSessionId}` : null,
    isAuthorized: canCount,
    lookupFn: lookupInventoryOperation,
    onSuccess: async (extended) => {
      currentSessionRef.current = {
        sessionId: extended.sessionId,
        productId: extended.productId,
      };
      setSession(extended);
      onSessionChanged(extended);
      setActionError("");
      setServerExpiredLocked(false);
      expirySyncKeyRef.current = null;
      onNotify(`Đã gia hạn phiên kiểm kê (${extended.extensionCount}/${extended.maxExtensions}).`);
    },
    onLookupSucceeded: async () => {
      onNotify("Lệnh gia hạn trước đó đã được xác nhận thành công.");
      await loadActiveSession();
    },
    onRejected: async (err) => {
      if (isSessionExpiredErrorCode(err.code)) {
        setServerExpiredLocked(true);
        await loadActiveSession(true);
      }
    },
  });

  const cancelSub = useOperationSubmission<CountSessionView>({
    tenantId,
    userId,
    operationType: "CANCEL_COUNT_SESSION",
    resourceScopeId: effectiveCancelSessionId ? `cancel-${effectiveCancelSessionId}` : null,
    isAuthorized: canCount,
    lookupFn: lookupInventoryOperation,
    onSuccess: async () => {
      await applyServerActiveSession(null, null, { justEndedLocally: true });
      onNotify("Đã hủy phiên kiểm kê.");
      await loadActiveSession();
    },
    onLookupSucceeded: async () => {
      await applyServerActiveSession(null, null, { justEndedLocally: true });
      onNotify("Lệnh hủy phiên kiểm kê trước đó đã hoàn tất.");
      await loadActiveSession();
    },
    onRejected: async (err) => {
      if (isSessionExpiredErrorCode(err.code)) {
        setCancelOpen(false);
        setServerExpiredLocked(true);
        await loadActiveSession(true);
      }
    },
  });

  const submitSub = useOperationSubmission<CountSubmissionResult>({
    tenantId,
    userId,
    operationType: "SUBMIT_COUNT",
    resourceScopeId: effectiveSubmitSessionId ? `submit-${effectiveSubmitSessionId}` : null,
    isAuthorized: canCount,
    lookupFn: lookupInventoryOperation,
    onSuccess: async (result) => {
      setCompletedResult(result);
      await applyServerActiveSession(null, null, { justEndedLocally: true });
      onNotify(
        result.deltaQuantity === 0
          ? "Kiểm kê khớp tồn sổ sách — hoàn thành phiên."
          : result.approvalBlockedReason
            ? "Đã ghi nhận kiểm kê, nhưng cần kiểm tra cảnh báo duyệt điều chỉnh."
            : "Đã gửi kết quả kiểm kê và tạo yêu cầu điều chỉnh chờ Chủ hộ duyệt.",
      );
      await loadActiveSession();
    },
    onLookupSucceeded: async () => {
      await applyServerActiveSession(null, null, { justEndedLocally: true });
      onNotify("Kết quả kiểm kê trước đó đã được ghi nhận trên máy chủ.");
      await loadActiveSession();
    },
    onRejected: async (err) => {
      if (isSessionExpiredErrorCode(err.code)) {
        setServerExpiredLocked(true);
        await loadActiveSession(true);
      }
    },
  });

  if (!canCount) {
    return (
      <section className="panel">
        <EmptyState text="Bạn không có quyền thực hiện kiểm kê tồn kho (inventory.count)." />
      </section>
    );
  }

  const effectiveNowMs = nowMs + clockOffsetMs;
  const remainingSeconds = session ? getRemainingSeconds(session.expiresAt, effectiveNowMs) : 0;
  const clientExpired = Boolean(session && session.status === "OPEN" && remainingSeconds === 0);
  const anyExpiredError =
    serverExpiredLocked ||
    isSessionExpiredErrorCode(submitSub.state.errorCode) ||
    isSessionExpiredErrorCode(extendSub.state.errorCode) ||
    isSessionExpiredErrorCode(cancelSub.state.errorCode);
  const sessionFormDisabled = clientExpired || anyExpiredError || expirySyncFailed;
  const metaReady = productMetaStatus === "ready" && sessionProduct !== null;
  const anyOperationLocked =
    openSub.isLocked || extendSub.isLocked || cancelSub.isLocked || submitSub.isLocked;
  const effectiveSourceIncidentId =
    session?.sourceIncidentId ?? recountTarget?.sourceIncidentId ?? sourceIncidentId ?? null;

  function handleActualInputChange(nextValue: string) {
    if (sessionFormDisabled || !metaReady) return;
    setActualInput(nextValue);
    setInputError("");
    setPreviewError("");
    setActionError("");
    setReasonError("");
    // Invalidate previous preview & any in-flight preview immediately when count changes
    previewSeqRef.current += 1;
    previewAbortRef.current?.abort();
    previewAbortRef.current = null;
    setPreviewLoading(false);
    setPreview(null);
    setPreviewBound(null);
    if (submitSub.canEdit) {
      submitSub.markEdited();
    }
  }

  async function handleOpenSession(target: {
    productId: string;
    recountOfAdjustmentId?: string | null;
    sourceIncidentId?: string | null;
    productMeta?: SelectedCountProduct;
  }) {
    if (anyOperationLocked) return;
    setActionError("");
    setServerExpiredLocked(false);
    setSessionEndedNotice("");
    if (target.productMeta) {
      setPickedProduct(target.productMeta);
    }
    const payload = {
      productId: target.productId,
      recountOfAdjustmentId: target.recountOfAdjustmentId ?? null,
      sourceIncidentId: target.sourceIncidentId ?? null,
    };
    await openSub.submit(
      payload,
      target.recountOfAdjustmentId
        ? `Mở phiên kiểm kê lại (${target.productMeta?.sku ?? target.productId})`
        : `Mở phiên kiểm kê (${target.productMeta?.sku ?? target.productId})`,
      (key) => openCountSession(payload, key),
    );
  }

  async function handlePreview() {
    if (
      !session ||
      session.status !== "OPEN" ||
      sessionFormDisabled ||
      !metaReady ||
      currentScale === null ||
      submitSub.isLocked
    ) {
      return;
    }
    const parsed = normalizeCountQuantityInput(actualInput, currentScale);
    if (!parsed.valid) {
      setInputError(parsed.error);
      setPreview(null);
      return;
    }
    setInputError("");
    setPreviewError("");
    setActionError("");

    const targetSessionId = session.sessionId;
    const targetProductId = session.productId;
    const seq = ++previewSeqRef.current;
    previewAbortRef.current?.abort();
    const controller = new AbortController();
    previewAbortRef.current = controller;
    setPreviewLoading(true);
    try {
      const result = await previewCountSession(targetSessionId, parsed.value, controller.signal);
      if (
        seq !== previewSeqRef.current ||
        currentSessionRef.current?.sessionId !== targetSessionId ||
        currentSessionRef.current?.productId !== targetProductId
      ) {
        return;
      }
      setPreview(result);
      setPreviewBound({
        sessionId: targetSessionId,
        productId: targetProductId,
        actualQuantity: parsed.value,
      });
      if (!result.reasonRequired) {
        setReasonCode("");
        setNote("");
        setReasonError("");
      }
    } catch (err) {
      if (
        seq !== previewSeqRef.current ||
        currentSessionRef.current?.sessionId !== targetSessionId
      ) {
        return;
      }
      if (err instanceof ApiError && err.code === "REQUEST_TIMEOUT") {
        setPreviewError("Xem trước quá thời gian chờ. Vui lòng thử lại.");
      } else if (err instanceof ApiError) {
        setPreviewError(mapStockCountErrorMessage(err.code, err.message));
        if (isSessionExpiredErrorCode(err.code)) {
          setServerExpiredLocked(true);
          void loadActiveSession(true);
        }
      } else {
        setPreviewError("Không thể xem trước chênh lệch.");
      }
      setPreview(null);
      setPreviewBound(null);
    } finally {
      if (seq === previewSeqRef.current) {
        setPreviewLoading(false);
      }
    }
  }

  async function handleExtend() {
    if (
      !session ||
      !canExtendSession(session) ||
      sessionFormDisabled ||
      extendSub.isBusy ||
      anyOperationLocked
    ) {
      return;
    }
    setActionError("");
    const stepKey = buildExtendRequestKey(session.sessionId, session.extensionCount);
    const payload = {
      sessionId: session.sessionId,
      step: session.extensionCount + 1,
    };
    await extendSub.submit(
      payload,
      `Gia hạn phiên kiểm kê (${sessionProduct?.sku ?? session.productId})`,
      (key) => extendCountSession(session.sessionId, key, payload.step),
      stepKey,
    );
  }

  async function handleConfirmCancel(event: FormEvent) {
    event.preventDefault();
    if (!session || cancelSub.isBusy) return;
    setCancelError("");
    const payload = {
      sessionId: session.sessionId,
      reason: cancelReason.trim() || null,
    };
    await cancelSub.submit(
      payload,
      `Hủy phiên kiểm kê (${sessionProduct?.sku ?? session.productId})`,
      (key) => cancelCountSession(session.sessionId, payload.reason, key),
    );
  }

  async function handleSubmitCount(event: FormEvent) {
    event.preventDefault();
    if (
      !session ||
      session.status !== "OPEN" ||
      sessionFormDisabled ||
      !metaReady ||
      currentScale === null ||
      submitSub.isLocked
    ) {
      return;
    }

    const parsed = normalizeCountQuantityInput(actualInput, currentScale);
    if (!parsed.valid) {
      setInputError(parsed.error);
      return;
    }
    const previewValidForCurrentSession =
      preview !== null &&
      previewBound !== null &&
      previewBound.sessionId === session.sessionId &&
      previewBound.productId === session.productId &&
      Math.round(previewBound.actualQuantity * 1000) === Math.round(parsed.value * 1000) &&
      Math.round(preview.actualQuantity * 1000) === Math.round(parsed.value * 1000);
    if (!previewValidForCurrentSession || !preview) {
      setPreview(null);
      setPreviewBound(null);
      setPreviewError("Vui lòng bấm 'Xem trước chênh lệch' cho phiên và số lượng hiện tại trước khi gửi.");
      return;
    }
    const reasonValidation = validateCountReason(
      preview.deltaQuantity,
      reasonCode || null,
      note,
    );
    if (reasonValidation) {
      setReasonError(reasonValidation);
      return;
    }

    setInputError("");
    setPreviewError("");
    setReasonError("");
    setActionError("");

    const expectedProductId = session.productId;
    const payload = {
      sessionId: session.sessionId,
      actualQuantity: parsed.value,
      reasonCode: preview.reasonRequired ? (reasonCode as DiscrepancyReasonCode) : null,
      note: note.trim() ? note.trim() : null,
    };

    await submitSub.submit(
      payload,
      `Gửi kết quả kiểm kê (${sessionProduct?.sku ?? session.productId})`,
      (key) =>
        submitCountSession(
          session.sessionId,
          {
            actualQuantity: payload.actualQuantity,
            reasonCode: payload.reasonCode,
            note: payload.note,
          },
          key,
          { expectedProductId },
        ),
    );
  }

  const openErrorText =
    openSub.state.errorCode && openSub.state.errorMessage
      ? mapStockCountErrorMessage(openSub.state.errorCode, openSub.state.errorMessage)
      : openSub.state.errorMessage ?? undefined;

  const submitErrorText =
    actionError ||
    (submitSub.state.errorCode
      ? mapStockCountErrorMessage(submitSub.state.errorCode, submitSub.state.errorMessage ?? undefined)
      : submitSub.state.errorMessage ?? undefined);

  const extendErrorText =
    extendSub.state.errorCode
      ? mapStockCountErrorMessage(extendSub.state.errorCode, extendSub.state.errorMessage ?? undefined)
      : extendSub.state.errorMessage ?? undefined;

  const cancelErrorText =
    cancelError ||
    (cancelSub.state.errorCode
      ? mapStockCountErrorMessage(cancelSub.state.errorCode, cancelSub.state.errorMessage ?? undefined)
      : cancelSub.state.errorMessage ?? undefined);

  return (
    <div className="stack">
      {effectiveSourceIncidentId && (
        <div
          role="note"
          style={{
            background: "#fff7ed",
            border: "1px solid #fdba74",
            padding: 12,
            borderRadius: 8,
            fontSize: 13,
          }}
        >
          <strong>Liên kết sự cố trả hàng ({effectiveSourceIncidentId}):</strong> Kiểm kê chỉ điều
          chỉnh tồn kho, không tự sửa hạn mức trả, số thực nhận hoặc tiền hoàn.
        </div>
      )}

      {sessionEndedNotice && (
        <div
          role="status"
          className="row between wrap"
          style={{ background: "#fffbeb", border: "1px solid #f59e0b", padding: 12, borderRadius: 8 }}
        >
          <span>{sessionEndedNotice}</span>
          <Button type="button" variant="secondary" onClick={() => setSessionEndedNotice("")}>
            Đóng
          </Button>
        </div>
      )}

      {sessionLoadError && (
        <div
          role="alert"
          className="row between wrap"
          style={{ background: "#fef2f2", border: "1px solid #fecaca", padding: 12, borderRadius: 8 }}
        >
          <span>{sessionLoadError}</span>
          <Button type="button" variant="secondary" onClick={() => void loadActiveSession()}>
            Tải lại
          </Button>
        </div>
      )}

      {(openSub.isLocked || openSub.state.errorMessage || openSub.refreshError) && (
        <RecoveryBanner
          state={openSub.state}
          formError={openErrorText}
          storageWarning={openSub.storageWarning}
          refreshError={openSub.refreshError}
          busy={openSub.isBusy}
          onCheckStatus={() => void openSub.checkStatus()}
          onRetryUnchanged={() =>
            void openSub.retryUncertain((key, p) => {
              const rec = p as {
                productId: string;
                recountOfAdjustmentId?: string | null;
                sourceIncidentId?: string | null;
              };
              return openCountSession(rec, key);
            })
          }
          onRetryRefresh={() => void loadActiveSession()}
        />
      )}

      {(extendSub.isLocked || extendSub.state.errorMessage || extendSub.refreshError) && (
        <RecoveryBanner
          state={extendSub.state}
          formError={extendErrorText}
          storageWarning={extendSub.storageWarning}
          refreshError={extendSub.refreshError}
          busy={extendSub.isBusy}
          onCheckStatus={() => void extendSub.checkStatus()}
          onRetryUnchanged={() =>
            void extendSub.retryUncertain((key, p) => {
              const rec = p as { sessionId: string; step?: number };
              return extendCountSession(rec.sessionId, key, rec.step);
            })
          }
          onRetryRefresh={() => void loadActiveSession()}
        />
      )}

      {(cancelSub.isLocked || cancelSub.state.errorMessage || cancelSub.refreshError) && (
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
          onRetryRefresh={() => void loadActiveSession()}
        />
      )}

      {(submitSub.isLocked || submitSub.state.errorMessage || submitSub.refreshError) && (
        <RecoveryBanner
          state={submitSub.state}
          formError={submitErrorText}
          storageWarning={submitSub.storageWarning}
          refreshError={submitSub.refreshError}
          busy={submitSub.isBusy}
          onCheckStatus={() => void submitSub.checkStatus()}
          onRetryUnchanged={() =>
            void submitSub.retryUncertain((key, p) => {
              const rec = p as {
                sessionId: string;
                actualQuantity: number;
                reasonCode: DiscrepancyReasonCode | null;
                note: string | null;
              };
              return submitCountSession(
                rec.sessionId,
                {
                  actualQuantity: rec.actualQuantity,
                  reasonCode: rec.reasonCode,
                  note: rec.note,
                },
                key,
                session?.sessionId === rec.sessionId ? { expectedProductId: session.productId } : undefined,
              );
            })
          }
          onVerifyReentered={() => {
            if (currentScale === null) return;
            const parsed = normalizeCountQuantityInput(actualInput, currentScale);
            if (!parsed.valid || !session) return;
            submitSub.verifyMissingPayload({
              sessionId: session.sessionId,
              actualQuantity: parsed.value,
              reasonCode: preview?.reasonRequired ? (reasonCode || null) : null,
              note: note.trim() ? note.trim() : null,
            });
          }}
          onRetryRefresh={() => void loadActiveSession()}
        />
      )}

      {loadingSession && <p className="muted">Đang kiểm tra phiên kiểm kê đang mở...</p>}

      {!loadingSession && completedResult && !session && !anyOperationLocked && (
        <section className="panel stack" aria-label="Kết quả gửi kiểm kê">
          <div className="row between wrap">
            <div>
              <h3>Đã ghi nhận kết quả kiểm kê</h3>
              <p className="subtle">Mã phiếu đếm: {completedResult.countId}</p>
            </div>
            <Badge tone={completedResult.deltaQuantity === 0 ? "green" : "amber"}>
              {completedResult.deltaQuantity === 0
                ? "Khớp tồn sổ sách"
                : completedResult.adjustmentStatus === "PENDING"
                  ? "Chờ Chủ hộ duyệt"
                  : "Hoàn thành"}
            </Badge>
          </div>

          <div className="row wrap" style={{ gap: 24 }}>
            <div>
              <span className="subtle">Tồn chốt sổ (S): </span>
              <strong>{completedResult.systemQuantity}</strong>
            </div>
            <div>
              <span className="subtle">Thực tế: </span>
              <strong>{completedResult.actualQuantity}</strong>
            </div>
            <div>
              <span className="subtle">Chênh lệch (Δ): </span>
              <strong>{formatSignedNumber(completedResult.deltaQuantity)}</strong>
            </div>
          </div>

          {completedResult.approvalBlockedReason && (
            <div
              role="alert"
              style={{ background: "#fffbeb", border: "1px solid #f59e0b", padding: 10, borderRadius: 8 }}
            >
              {mapStockCountErrorMessage(completedResult.approvalBlockedReason)}
            </div>
          )}

          <div className="row wrap">
            <Button
              type="button"
              onClick={() => {
                setCompletedResult(null);
                setPickedProduct(null);
              }}
            >
              Kiểm kê sản phẩm tiếp theo
            </Button>
            {onCompletedViewHistory && (
              <Button type="button" variant="secondary" onClick={onCompletedViewHistory}>
                Xem lịch sử kiểm kê
              </Button>
            )}
          </div>
        </section>
      )}

      {!loadingSession && !session && !completedResult && !anyOperationLocked && (
        <section className="panel stack">
          {recountTarget ? (
            <div className="stack">
              <div className="row between wrap">
                <div>
                  <h3>Kiểm kê lại từ yêu cầu điều chỉnh</h3>
                  <p className="subtle">
                    Sản phẩm:{" "}
                    <strong>
                      {recountTarget.sku ?? `SP (${recountTarget.productId.slice(0, 8)})`}
                    </strong>{" "}
                    {recountTarget.productName ? `· ${recountTarget.productName} ` : ""}· Yêu cầu
                    gốc: {recountTarget.adjustmentId}
                  </p>
                </div>
                <Badge tone="amber">Kiểm kê lại</Badge>
              </div>
              <div className="row wrap">
                <Button
                  type="button"
                  disabled={openSub.isBusy}
                  onClick={() =>
                    void handleOpenSession({
                      productId: recountTarget.productId,
                      recountOfAdjustmentId: recountTarget.adjustmentId,
                      sourceIncidentId: recountTarget.sourceIncidentId ?? sourceIncidentId,
                      productMeta:
                        recountTarget.sku &&
                        recountTarget.productName &&
                        recountTarget.unitCode &&
                        typeof recountTarget.quantityScale === "number"
                          ? {
                              productId: recountTarget.productId,
                              sku: recountTarget.sku,
                              productName: recountTarget.productName,
                              unitCode: recountTarget.unitCode,
                              quantityScale: recountTarget.quantityScale,
                            }
                          : undefined,
                    })
                  }
                >
                  {openSub.isBusy ? "Đang mở phiên..." : "Bắt đầu kiểm kê lại"}
                </Button>
                {onClearRecountTarget && (
                  <Button type="button" variant="secondary" onClick={onClearRecountTarget}>
                    Chọn sản phẩm khác
                  </Button>
                )}
              </div>
            </div>
          ) : (
            <>
              <div className="row between wrap">
                <div>
                  <h3>Mở phiên kiểm kê mù (1 sản phẩm / phiên)</h3>
                  <p className="subtle">
                    Hệ thống sẽ khóa kiểm kê theo sản phẩm và ẩn tồn sổ sách cho đến khi bạn xem trước
                    chênh lệch.
                  </p>
                </div>
                {effectivePickedProduct && (
                  <Button
                    type="button"
                    disabled={openSub.isBusy}
                    onClick={() =>
                      void handleOpenSession({
                        productId: effectivePickedProduct.productId,
                        sourceIncidentId,
                        productMeta: effectivePickedProduct,
                      })
                    }
                  >
                    {openSub.isBusy
                      ? "Đang mở phiên..."
                      : `Mở phiên: ${effectivePickedProduct.sku}`}
                  </Button>
                )}
              </div>

              <SearchInput
                value={productQuery}
                onChange={(val) => {
                  setLoadingProducts(true);
                  setProductQuery(val);
                }}
                placeholder="Tìm sản phẩm theo tên, SKU, mã vạch..."
              />

              {catalogError && <p className="form-error">{catalogError}</p>}
              {loadingProducts ? (
                <p className="muted">Đang tải danh sách sản phẩm...</p>
              ) : catalogProducts.length === 0 ? (
                <EmptyState text="Không tìm thấy sản phẩm đang bán phù hợp." />
              ) : (
                <div className="table-scroll">
                  <table>
                    <thead>
                      <tr>
                        <th>Sản phẩm</th>
                        <th>Đơn vị</th>
                        <th>Thao tác</th>
                      </tr>
                    </thead>
                    <tbody>
                      {catalogProducts.map((item) => {
                        const isPicked = effectivePickedProduct?.productId === item.productId;
                        return (
                          <tr key={item.productId}>
                            <td>
                              <strong>{item.sku}</strong> · {item.productName}
                            </td>
                            <td>{unitLabel(item.unitCode)}</td>
                            <td>
                              <div className="table-actions">
                                <button
                                  type="button"
                                  disabled={openSub.isBusy}
                                  onClick={() =>
                                    void handleOpenSession({
                                      productId: item.productId,
                                      sourceIncidentId:
                                        initialProduct && item.productId !== initialProduct.productId
                                          ? null
                                          : sourceIncidentId,
                                      productMeta: {
                                        productId: item.productId,
                                        sku: item.sku,
                                        productName: item.productName,
                                        unitCode: item.unitCode,
                                        quantityScale: item.quantityScale,
                                      },
                                    })
                                  }
                                >
                                  {isPicked ? "Mở phiên đã chọn" : "Mở phiên kiểm kê"}
                                </button>
                              </div>
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              )}
            </>
          )}
        </section>
      )}

      {!loadingSession && session && session.status === "OPEN" && (
        <section className="panel stack" aria-label="Phiên kiểm kê mù đang mở">
          <div className="row between wrap">
            <div>
              <h3>
                Phiên kiểm kê mù:{" "}
                {sessionProduct
                  ? `${sessionProduct.sku} · ${sessionProduct.productName}`
                  : `Sản phẩm ${session.productId.slice(0, 8)}`}
              </h3>
              <p className="subtle">
                Đơn vị: {unitLabel(sessionProduct?.unitCode)} · Đã gia hạn{" "}
                {session.extensionCount}/{session.maxExtensions} lần
                {session.recountOfAdjustmentId
                  ? ` · Kiểm kê lại yêu cầu ${session.recountOfAdjustmentId}`
                  : ""}
              </p>
            </div>
            <div className="row wrap">
              <Badge tone={sessionFormDisabled ? "red" : remainingSeconds <= 120 ? "amber" : "blue"}>
                {sessionFormDisabled
                  ? "Phiên đã hết hạn / đã đóng"
                  : `Còn ${formatRemainingDuration(remainingSeconds)}`}
              </Badge>
              <Button
                type="button"
                variant="secondary"
                onClick={() => void loadActiveSession(false)}
              >
                Đồng bộ phiên
              </Button>
              {canExtendSession(session) && (
                <Button
                  type="button"
                  variant="secondary"
                  disabled={sessionFormDisabled || extendSub.isBusy || anyOperationLocked}
                  onClick={() => void handleExtend()}
                >
                  {extendSub.isBusy ? "Đang gia hạn..." : "Gia hạn (+10 phút)"}
                </Button>
              )}
              <Button
                type="button"
                variant="secondary"
                disabled={cancelSub.isBusy || submitSub.isLocked}
                onClick={() => {
                  setCancelError("");
                  setCancelOpen(true);
                }}
              >
                Hủy phiên
              </Button>
            </div>
          </div>

          {productMetaStatus === "error" && (
            <div
              role="alert"
              className="row between wrap"
              style={{ background: "#fffbeb", border: "1px solid #f59e0b", padding: 12, borderRadius: 8 }}
            >
              <span>{productMetaError}</span>
              <Button
                type="button"
                variant="secondary"
                onClick={() => void resolveSessionProduct(session.productId, session.sessionId)}
              >
                Thử tải lại thông tin sản phẩm
              </Button>
            </div>
          )}

          {sessionFormDisabled ? (
            <div
              role="alert"
              className="row between wrap"
              style={{ background: "#fef2f2", border: "1px solid #fecaca", padding: 12, borderRadius: 8 }}
            >
              <span>
                {expirySyncFailed
                  ? "Không thể đồng bộ thời hạn phiên với máy chủ. Tạm khóa thao tác gửi cho tới khi xác minh lại."
                  : "Phiên kiểm kê đã hết hạn hoặc đã kết thúc trên hệ thống. Không thể tiếp tục đếm hoặc gửi số liệu cho phiên này."}
              </span>
              <Button
                type="button"
                variant="secondary"
                onClick={() => {
                  setExpirySyncFailed(false);
                  setServerExpiredLocked(false);
                  void loadActiveSession(true);
                }}
              >
                Đồng bộ trạng thái phiên
              </Button>
            </div>
          ) : (
            <form className="stack" onSubmit={handleSubmitCount} noValidate>
              <div
                style={{
                  background: "#f8fafc",
                  border: "1px solid #e2e8f0",
                  padding: 12,
                  borderRadius: 8,
                  fontSize: 13,
                }}
              >
                Chế độ đếm mù: chỉ đếm hàng còn bán được; để riêng hàng mới giao hoặc hàng hư hỏng chờ
                loại bỏ. Tồn chốt sổ chỉ hiển thị sau khi bạn bấm{" "}
                <strong>Xem trước chênh lệch</strong>.
              </div>

              <div className="row wrap" style={{ alignItems: "flex-end" }}>
                <div style={{ minWidth: 240 }}>
                  <Field
                    label={`Số lượng thực tế (${unitLabel(sessionProduct?.unitCode)})`}
                    name="actualQuantity"
                    value={actualInput}
                    error={inputError}
                    disabled={!metaReady || !submitSub.canEditInputs || submitSub.isLocked}
                    placeholder={
                      currentScale === null
                        ? "Đang chờ đơn vị tính..."
                        : currentScale === 0
                          ? "Ví dụ: 12"
                          : "Ví dụ: 12.5"
                    }
                    onChange={(e) => handleActualInputChange(e.target.value)}
                  />
                </div>
                <Button
                  type="button"
                  variant="secondary"
                  disabled={
                    !metaReady ||
                    previewLoading ||
                    submitSub.isLocked ||
                    !submitSub.canEditInputs
                  }
                  onClick={() => void handlePreview()}
                >
                  {previewLoading ? "Đang xem trước..." : "Xem trước chênh lệch"}
                </Button>
              </div>

              {previewError && (
                <p role="alert" className="form-error">
                  {previewError}
                </p>
              )}

              {preview !== null && (
                <div
                  data-testid="blind-count-preview-card"
                  className="stack"
                  style={{
                    background: preview.deltaQuantity === 0 ? "#f0fdf4" : "#fffbeb",
                    border: `1px solid ${preview.deltaQuantity === 0 ? "#86efac" : "#fcd34d"}`,
                    padding: 12,
                    borderRadius: 8,
                  }}
                >
                  <div className="row wrap" style={{ gap: 24 }}>
                    <div>
                      <span className="subtle">Tồn chốt sổ (S): </span>
                      <strong data-testid="preview-cutoff-system">
                        {preview.cutoffSystemQuantity} {unitLabel(sessionProduct?.unitCode)}
                      </strong>
                    </div>
                    <div>
                      <span className="subtle">Thực tế đếm được: </span>
                      <strong data-testid="preview-actual">
                        {preview.actualQuantity} {unitLabel(sessionProduct?.unitCode)}
                      </strong>
                    </div>
                    <div>
                      <span className="subtle">Chênh lệch (Δ): </span>
                      <strong data-testid="preview-delta">
                        {formatSignedNumber(preview.deltaQuantity)}{" "}
                        {unitLabel(sessionProduct?.unitCode)}
                      </strong>
                    </div>
                  </div>

                  {preview.reasonRequired && (
                    <div className="stack" style={{ gap: 12 }}>
                      <div className="field">
                        <label htmlFor="discrepancy-reason">Lý do chênh lệch (bắt buộc)</label>
                        <select
                          id="discrepancy-reason"
                          value={reasonCode}
                          disabled={!submitSub.canEditInputs || submitSub.isLocked}
                          onChange={(e) => {
                            setReasonCode(e.target.value as DiscrepancyReasonCode | "");
                            setReasonError("");
                            if (submitSub.canEdit) submitSub.markEdited();
                          }}
                        >
                          <option value="">-- Chọn lý do --</option>
                          {DISCREPANCY_REASONS.map((r) => (
                            <option key={r.code} value={r.code}>
                              {r.label}
                            </option>
                          ))}
                        </select>
                      </div>

                      <div className="field">
                        <label htmlFor="discrepancy-note">
                          Ghi chú{" "}
                          {reasonCode === "OTHER"
                            ? "(bắt buộc khi chọn Khác)"
                            : "(tối đa 500 ký tự)"}
                        </label>
                        <textarea
                          id="discrepancy-note"
                          rows={2}
                          maxLength={500}
                          value={note}
                          disabled={!submitSub.canEditInputs || submitSub.isLocked}
                          onChange={(e) => {
                            setNote(e.target.value);
                            setReasonError("");
                            if (submitSub.canEdit) submitSub.markEdited();
                          }}
                          placeholder="Mô tả nguyên nhân chênh lệch..."
                        />
                      </div>

                      {reasonError && (
                        <p role="alert" className="form-error">
                          {reasonError}
                        </p>
                      )}
                    </div>
                  )}
                </div>
              )}

              <div className="row wrap">
                <Button
                  type="submit"
                  disabled={
                    submitSub.isBusy ||
                    submitSub.isLocked ||
                    preview === null ||
                    !submitSub.canEditInputs
                  }
                >
                  {submitSub.isBusy ? "Đang gửi kết quả..." : "Gửi kết quả kiểm kê"}
                </Button>
              </div>
            </form>
          )}
        </section>
      )}

      {cancelOpen && session && (
        <Modal
          title="Xác nhận hủy phiên kiểm kê"
          onClose={() => {
            if (!cancelSub.isBusy) setCancelOpen(false);
          }}
        >
          <form className="stack" onSubmit={handleConfirmCancel}>
            <p className="subtle">
              Hủy phiên kiểm kê sẽ giải phóng khóa kiểm kê sản phẩm{" "}
              <strong>{sessionProduct?.sku ?? session.productId}</strong> và không tạo điều chỉnh tồn
              kho.
            </p>
            <Field
              label="Lý do hủy phiên (tùy chọn)"
              name="cancelReason"
              value={cancelReason}
              disabled={cancelSub.isBusy || cancelSub.isLocked}
              placeholder="Ví dụ: Chọn nhầm sản phẩm"
              onChange={(e) => setCancelReason(e.target.value)}
            />
            <div className="modal-actions">
              <Button
                type="button"
                variant="secondary"
                disabled={cancelSub.isBusy}
                onClick={() => setCancelOpen(false)}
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
    </div>
  );
}
