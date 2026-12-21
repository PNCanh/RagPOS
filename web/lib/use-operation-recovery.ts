"use client";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { ApiError } from "@/lib/api-client";
import {
  applyApiRejectionOutcome,
  buildRecoveryStorageKey,
  canEditForm,
  canEditFormInputs,
  createInitialSubmissionState,
  inflightRecoveryStore,
  isLockedStatus,
  onDefinitiveBusinessReject,
  onFormEdited,
  onLookupResult,
  onPermissionRevokedWhileUncertain,
  onSessionOrPermissionRestored,
  onSucceeded,
  onUncertainOrTransientError,
  retryUnchangedSubmit,
  verifyReenteredPayloadForMissingRecovery,
  type RecoveryContextKey,
  type SubmissionState,
} from "@/lib/submission-guard";
import type { LineErrorDto, OperationStatusView } from "@/types/product-inventory";

export type ResultClassification = "SUCCEEDED" | "INCOMPLETE_LOCKED" | "FAILED_DEFINITIVE";

export interface UseOperationSubmissionOptions<TResult> {
  tenantId: string;
  userId: string;
  operationType: string;
  resourceScopeId?: string | null;
  isAuthorized?: boolean;
  lookupFn: (
    operationType: string,
    requestKey: string,
    expectedResourceId?: string | null,
  ) => Promise<OperationStatusView>;
  classifyResult?: (result: TResult) => ResultClassification;
  formatResultMessage?: (result: TResult) => string;
  onSuccess?: (result: TResult) => Promise<void> | void;
  onLookupSucceeded?: (lookup: OperationStatusView) => Promise<void> | void;
  onRejected?: (err: ApiError) => Promise<void> | void;
}

export function extractExpectedResourceId(
  operationType: string,
  scope?: string | null,
  canonicalPayload?: unknown,
): string | null {
  if (scope) {
    const prefixes: Record<string, string> = {
      UPDATE_PRODUCT: "update-",
      CHANGE_PRODUCT_STATUS: "status-",
      UPDATE_CATEGORY: "cat-",
      UPDATE_THRESHOLD: "thr-",
      RETRY_INITIAL_STOCK: "retry-init-",
      EXTEND_COUNT_SESSION: "extend-",
      CANCEL_COUNT_SESSION: "cancel-",
      APPROVE_ADJUSTMENT: "approve-",
      REJECT_ADJUSTMENT: "reject-",
      WITHDRAW_ADJUSTMENT: "withdraw-",
    };
    const prefix = prefixes[operationType];
    if (prefix && scope.startsWith(prefix)) {
      const rest = scope.slice(prefix.length).trim();
      if (rest) return rest;
    }
  }
  if (canonicalPayload && typeof canonicalPayload === "object") {
    const rec = canonicalPayload as Record<string, unknown>;
    if (
      (operationType === "APPROVE_ADJUSTMENT" ||
        operationType === "REJECT_ADJUSTMENT" ||
        operationType === "WITHDRAW_ADJUSTMENT") &&
      typeof rec.adjustmentId === "string" &&
      rec.adjustmentId.trim()
    ) {
      return rec.adjustmentId.trim();
    }
    if (
      (operationType === "EXTEND_COUNT_SESSION" || operationType === "CANCEL_COUNT_SESSION") &&
      typeof rec.sessionId === "string" &&
      rec.sessionId.trim()
    ) {
      return rec.sessionId.trim();
    }
  }
  return null;
}

function resolveRestoredContext(ctx: RecoveryContextKey, isAuthorized: boolean) {
  const restored = inflightRecoveryStore.restoreState(ctx);
  let next = restored.state;
  if (isLockedStatus(next.status)) {
    if (!isAuthorized && next.status === "UNCERTAIN_LOCKED") {
      next = onPermissionRevokedWhileUncertain(
        next,
        "Tài khoản hiện không đủ quyền cho thao tác đang chờ xử lý trước đó.",
      );
      inflightRecoveryStore.saveState(ctx, next);
    } else if (
      isAuthorized &&
      (next.status === "SESSION_EXPIRED_UNCERTAIN" || next.status === "PERMISSION_REVOKED_UNCERTAIN")
    ) {
      next = onSessionOrPermissionRestored(next);
      inflightRecoveryStore.saveState(ctx, next);
    }
  }
  return {
    state: next,
    corrupted: restored.corrupted,
    warningMessage: restored.warningMessage,
  };
}

export function useOperationSubmission<TResult>({
  tenantId,
  userId,
  operationType,
  resourceScopeId = null,
  isAuthorized = true,
  lookupFn,
  classifyResult,
  formatResultMessage,
  onSuccess,
  onLookupSucceeded,
  onRejected,
}: UseOperationSubmissionOptions<TResult>) {
  const ctx: RecoveryContextKey = useMemo(
    () => ({
      tenantId,
      userId,
      operationType,
      resourceScopeId,
    }),
    [tenantId, userId, operationType, resourceScopeId],
  );
  const syncSignature = `${buildRecoveryStorageKey(tenantId, userId, operationType, resourceScopeId)}|${isAuthorized}`;

  const [prevSignature, setPrevSignature] = useState(syncSignature);
  const [state, setState] = useState<SubmissionState>(() => resolveRestoredContext(ctx, isAuthorized).state);
  const stateRef = useRef<SubmissionState>(state);
  const signatureRef = useRef<string>(syncSignature);
  const mountedRef = useRef(true);
  const activePromiseRef = useRef(false);
  const autoLookupRunKeysRef = useRef<Set<string>>(new Set());

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);
  const [storageWarning, setStorageWarning] = useState<string | null>(
    () => resolveRestoredContext(ctx, isAuthorized).warningMessage,
  );
  const [corruptedRecovery, setCorruptedRecovery] = useState<boolean>(
    () => resolveRestoredContext(ctx, isAuthorized).corrupted,
  );
  const [isCheckingStatus, setIsCheckingStatus] = useState(false);
  const [refreshError, setRefreshError] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [lineErrors, setLineErrors] = useState<LineErrorDto[]>([]);

  if (prevSignature !== syncSignature) {
    setPrevSignature(syncSignature);
    const resolved = resolveRestoredContext(ctx, isAuthorized);
    setState(resolved.state);
    setStorageWarning(resolved.warningMessage);
    setCorruptedRecovery(resolved.corrupted);
    setRefreshError(null);
    setFieldErrors({});
    setLineErrors([]);
  }

  useEffect(() => {
    stateRef.current = state;
  }, [state]);

  useEffect(() => {
    signatureRef.current = syncSignature;
  }, [syncSignature]);

  const applyState = useCallback(
    (next: SubmissionState) => {
      stateRef.current = next;
      setState(next);
      inflightRecoveryStore.saveState(ctx, next);
    },
    [ctx],
  );

  const runPostCommitCallback = useCallback(async (fn: (() => Promise<void> | void) | undefined, expectedSig: string) => {
    if (!fn) return;
    try {
      await fn();
      if (signatureRef.current === expectedSig) {
        setRefreshError(null);
      }
    } catch (err) {
      if (signatureRef.current === expectedSig) {
        setRefreshError(err instanceof Error ? err.message : "Không thể tải lại dữ liệu sau khi lưu.");
      }
    }
  }, []);

  const performLookup = useCallback(
    async (currentState: SubmissionState, runSig = signatureRef.current): Promise<SubmissionState> => {
      if (!currentState.requestKey) return currentState;
      const expectedResourceId = extractExpectedResourceId(
        ctx.operationType,
        ctx.resourceScopeId,
        currentState.canonicalPayload,
      );
      try {
        const lookup = await lookupFn(ctx.operationType, currentState.requestKey, expectedResourceId);
        if (signatureRef.current !== runSig) {
          return currentState;
        }
        if (
          lookup.status === "SUCCEEDED" &&
          expectedResourceId &&
          lookup.resourceId &&
          lookup.resourceId !== expectedResourceId
        ) {
          return currentState;
        }
        const reconciled = onLookupResult(currentState, lookup);
        applyState(reconciled);
        if (reconciled.status === "RESOLVED_SUCCEEDED") {
          setFieldErrors({});
          setLineErrors([]);
          await runPostCommitCallback(
            onLookupSucceeded ? () => onLookupSucceeded(lookup) : undefined,
            runSig,
          );
        }
        return reconciled;
      } catch (err) {
        if (signatureRef.current !== runSig) {
          return currentState;
        }
        if (err instanceof ApiError && err.rejectionClass === "AUTH_OR_PERMISSION") {
          const authState = applyApiRejectionOutcome(
            currentState,
            err.rejectionClass,
            err.message,
            err.code,
            err.status,
          );
          applyState(authState);
          return authState;
        }
        return currentState;
      }
    },
    [applyState, ctx.operationType, ctx.resourceScopeId, lookupFn, onLookupSucceeded, runPostCommitCallback],
  );

  // D6-04A: Auto-reconcile restored locked records on mount / permission restore (single deduplicated lookup)
  useEffect(() => {
    if (
      !isAuthorized ||
      activePromiseRef.current ||
      !state.requestKey ||
      !isLockedStatus(state.status) ||
      state.status === "SUBMITTING" ||
      state.status === "CORRUPTED_RECOVERY_LOCKED" ||
      state.status === "PERMISSION_REVOKED_UNCERTAIN"
    ) {
      return;
    }
    const dedupToken = `${syncSignature}|${state.requestKey}`;
    if (autoLookupRunKeysRef.current.has(dedupToken)) {
      return;
    }
    autoLookupRunKeysRef.current.add(dedupToken);
    const expectedSig = syncSignature;
    activePromiseRef.current = true;
    setIsCheckingStatus(true);
    void performLookup(state, expectedSig).finally(() => {
      activePromiseRef.current = false;
      if (mountedRef.current) {
        setIsCheckingStatus(false);
      }
    });
  }, [isAuthorized, performLookup, state, syncSignature]);

  const handleFailure = useCallback(
    async (baseState: SubmissionState, err: unknown, runSig: string) => {
      if (signatureRef.current !== runSig) return;
      if (err instanceof ApiError) {
        setFieldErrors(err.fieldErrors ?? {});
        setLineErrors(err.lineErrors ?? []);
        const afterOutcome = applyApiRejectionOutcome(
          baseState,
          err.rejectionClass,
          err.message,
          err.code,
          err.status,
        );
        applyState(afterOutcome);
        if (afterOutcome.status === "REJECTED_EDITABLE" && onRejected) {
          await onRejected(err);
          return;
        }
        if (
          afterOutcome.status === "CONFLICT_LOCKED" ||
          afterOutcome.status === "UNCERTAIN_LOCKED"
        ) {
          if (afterOutcome.requestKey) {
            autoLookupRunKeysRef.current.add(`${runSig}|${afterOutcome.requestKey}`);
          }
          await performLookup(afterOutcome, runSig);
        }
        return;
      }
      const fallback = applyApiRejectionOutcome(
        baseState,
        "TRANSIENT_OR_UNCERTAIN",
        err instanceof Error
          ? err.message
          : "Mất kết nối hoặc chưa xác định được kết quả. Không đổi khóa; vui lòng kiểm tra lại.",
      );
      applyState(fallback);
      if (fallback.requestKey) {
        autoLookupRunKeysRef.current.add(`${runSig}|${fallback.requestKey}`);
      }
      await performLookup(fallback, runSig);
    },
    [applyState, onRejected, performLookup],
  );

  const handleWriteResult = useCallback(
    async (baseState: SubmissionState, res: TResult, runSig: string) => {
      if (signatureRef.current !== runSig) return;
      const classification = classifyResult ? classifyResult(res) : "SUCCEEDED";
      if (classification === "SUCCEEDED") {
        const doneState = onSucceeded(baseState);
        applyState(doneState);
        setFieldErrors({});
        setLineErrors([]);
        await runPostCommitCallback(onSuccess ? () => onSuccess(res) : undefined, runSig);
        return;
      }
      if (classification === "FAILED_DEFINITIVE") {
        const msg = formatResultMessage
          ? formatResultMessage(res)
          : "Thao tác đã thất bại dứt điểm trên máy chủ.";
        applyState(onDefinitiveBusinessReject(baseState, msg, "FAILED"));
        await runPostCommitCallback(onSuccess ? () => onSuccess(res) : undefined, runSig);
        return;
      }
      // INCOMPLETE_LOCKED (e.g. RETRY_INITIAL_STOCK 200 with PENDING / RETRY_REQUIRED)
      const pendingMsg = formatResultMessage
        ? formatResultMessage(res)
        : "Thao tác vẫn đang chờ hoặc cần thử lại. Giữ nguyên khóa thao tác hiện tại.";
      const lockedState = onUncertainOrTransientError(baseState, pendingMsg, "INCOMPLETE_BUSINESS_STATUS");
      if (lockedState.requestKey) {
        autoLookupRunKeysRef.current.add(`${runSig}|${lockedState.requestKey}`);
      }
      applyState(lockedState);
      await runPostCommitCallback(onSuccess ? () => onSuccess(res) : undefined, runSig);
    },
    [applyState, classifyResult, formatResultMessage, onSuccess, runPostCommitCallback],
  );

  const submit = useCallback(
    async (
      payload: unknown,
      summaryLabel: string,
      executeFn: (requestKey: string, canonicalPayload: unknown) => Promise<TResult>,
      customRequestKey?: string | null,
    ): Promise<TResult | null> => {
      if (activePromiseRef.current || isLockedStatus(stateRef.current.status)) {
        return null;
      }
      const started = inflightRecoveryStore.startSubmission(
        ctx,
        payload,
        summaryLabel,
        stateRef.current,
        customRequestKey,
      );
      if (started.warningMessage) {
        setStorageWarning(started.warningMessage);
      }
      if (!started.started || !started.state.requestKey) {
        stateRef.current = started.state;
        setState(started.state);
        return null;
      }

      const runSig = signatureRef.current;
      activePromiseRef.current = true;
      setRefreshError(null);
      setFieldErrors({});
      setLineErrors([]);
      stateRef.current = started.state;
      setState(started.state);

      let res: TResult;
      try {
        res = await executeFn(started.state.requestKey, started.state.canonicalPayload);
      } catch (err) {
        try {
          await handleFailure(started.state, err, runSig);
        } finally {
          activePromiseRef.current = false;
        }
        return null;
      }

      try {
        await handleWriteResult(started.state, res, runSig);
        return res;
      } finally {
        activePromiseRef.current = false;
      }
    },
    [ctx, handleFailure, handleWriteResult],
  );

  const retryUncertain = useCallback(
    async (
      executeFn: (requestKey: string, canonicalPayload: unknown) => Promise<TResult>,
    ): Promise<TResult | null> => {
      if (activePromiseRef.current) return null;
      const cur = stateRef.current;
      if (cur.status !== "UNCERTAIN_LOCKED" || !cur.requestKey || cur.canonicalPayload === null) {
        return null;
      }
      const runSig = signatureRef.current;
      const retrying = retryUnchangedSubmit(cur);
      activePromiseRef.current = true;
      setRefreshError(null);
      applyState(retrying);

      let res: TResult;
      try {
        res = await executeFn(cur.requestKey, cur.canonicalPayload);
      } catch (err) {
        try {
          await handleFailure(retrying, err, runSig);
        } finally {
          activePromiseRef.current = false;
        }
        return null;
      }

      try {
        await handleWriteResult(retrying, res, runSig);
        return res;
      } finally {
        activePromiseRef.current = false;
      }
    },
    [applyState, handleFailure, handleWriteResult],
  );

  const checkStatus = useCallback(async () => {
    if (activePromiseRef.current || !stateRef.current.requestKey) return;
    const runSig = signatureRef.current;
    activePromiseRef.current = true;
    setIsCheckingStatus(true);
    try {
      await performLookup(stateRef.current, runSig);
    } finally {
      activePromiseRef.current = false;
      setIsCheckingStatus(false);
    }
  }, [performLookup]);

  const verifyMissingPayload = useCallback(
    (reenteredPayload: unknown) => {
      const next = verifyReenteredPayloadForMissingRecovery(stateRef.current, reenteredPayload);
      applyState(next);
      return next.status === "UNCERTAIN_LOCKED";
    },
    [applyState],
  );

  const releaseMissingNotFound = useCallback(() => {
    const cur = stateRef.current;
    if (cur.status !== "RECOVERY_PAYLOAD_MISSING" || cur.lastLookupStatus !== "NOT_FOUND") {
      return false;
    }
    applyState(createInitialSubmissionState());
    setFieldErrors({});
    setLineErrors([]);
    return true;
  }, [applyState]);

  const markEdited = useCallback(() => {
    if (!canEditForm(stateRef.current)) return;
    const next = onFormEdited(stateRef.current);
    stateRef.current = next;
    setState(next);
  }, []);

  const resetAfterResolved = useCallback(() => {
    if (isLockedStatus(stateRef.current.status)) return;
    const next = createInitialSubmissionState();
    stateRef.current = next;
    setState(next);
    setRefreshError(null);
    setFieldErrors({});
    setLineErrors([]);
  }, []);

  return {
    state,
    isLocked: isLockedStatus(state.status),
    isSubmitting: state.status === "SUBMITTING",
    isCheckingStatus,
    isBusy: state.status === "SUBMITTING" || isCheckingStatus,
    canEdit: canEditForm(state),
    canEditInputs: canEditFormInputs(state),
    isPayloadMissing: state.status === "RECOVERY_PAYLOAD_MISSING",
    storageWarning,
    corruptedRecovery,
    refreshError,
    setRefreshError,
    fieldErrors,
    lineErrors,
    setFieldErrors,
    setLineErrors,
    submit,
    retryUncertain,
    checkStatus,
    verifyMissingPayload,
    releaseMissingNotFound,
    markEdited,
    resetAfterResolved,
  };
}
