"use client";
import { useCallback, useEffect, useRef, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Field, Modal } from "@/components/ui";
import { ApiError } from "@/lib/api-client";
import {
  applyApiRejectionOutcome,
  inflightRecoveryStore,
  isLockedStatus,
  onLookupResult,
  onSucceeded,
  retryUnchangedSubmit,
  verifyReenteredPayloadForMissingRecovery,
  type SubmissionState,
} from "@/lib/submission-guard";
import { RecoveryBanner } from "@/lib/recovery-banner";
import { useOperationSubmission } from "@/lib/use-operation-recovery";
import {
  createCategory,
  lookupProductOperation,
  renameCategory,
  toggleCategoryStatus,
} from "@/features/products/api";
import { validateCategoryName } from "@/features/products/validation";
import type { CategoryRecord } from "@/types/product-inventory";

interface CategoryRowRecovery {
  categoryId: string;
  scope: string;
  state: SubmissionState;
}

type CategoryUpdateCanonical =
  | { action: "update"; categoryId: string; categoryName: string }
  | { action: "activate" | "deactivate"; categoryId: string; categoryName?: string };

function loadInitialCatRecovery(tenantId: string, userId: string): CategoryRowRecovery | null {
  const activeEntries = inflightRecoveryStore
    .listActiveForUser(tenantId, userId)
    .filter((entry) => entry.ctx.operationType === "UPDATE_CATEGORY");
  if (activeEntries.length === 0) return null;
  const entry = activeEntries[0];
  const scope = entry.ctx.resourceScopeId ?? "global";
  const categoryId = scope.startsWith("cat-") ? scope.slice(4) : "";
  return { categoryId, scope, state: entry.state };
}

export function CategoryManagerModal({
  tenantId,
  userId,
  categories,
  canManage,
  onClose,
  onChanged,
  onNotify,
}: {
  tenantId: string;
  userId: string;
  categories: CategoryRecord[];
  canManage: boolean;
  onClose: () => void;
  onChanged: () => Promise<void> | void;
  onNotify: (message: string) => void;
}) {
  const [newName, setNewName] = useState("");
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editingName, setEditingName] = useState("");
  const [validationError, setValidationError] = useState("");
  const [catBusy, setCatBusy] = useState(false);
  const [catRefreshError, setCatRefreshError] = useState<string | null>(null);
  const userCtxSig = `${tenantId}|${userId}`;
  const [prevUserCtxSig, setPrevUserCtxSig] = useState(userCtxSig);
  const [catRecovery, setCatRecovery] = useState<CategoryRowRecovery | null>(() =>
    loadInitialCatRecovery(tenantId, userId),
  );
  if (prevUserCtxSig !== userCtxSig) {
    setPrevUserCtxSig(userCtxSig);
    setCatRecovery(loadInitialCatRecovery(tenantId, userId));
  }
  const autoLookedUpKeysRef = useRef<Set<string>>(new Set());

  const createSub = useOperationSubmission<CategoryRecord>({
    tenantId,
    userId,
    operationType: "CREATE_CATEGORY",
    resourceScopeId: "create-category",
    isAuthorized: canManage,
    lookupFn: lookupProductOperation,
    onSuccess: async () => {
      setNewName("");
      onNotify("Đã tạo danh mục mới.");
      await onChanged();
    },
    onLookupSucceeded: async () => {
      setNewName("");
      onNotify("Danh mục trước đó đã được xác nhận tạo thành công.");
      await onChanged();
    },
  });

  const safeRefresh = useCallback(async () => {
    try {
      await onChanged();
      setCatRefreshError(null);
    } catch (err) {
      setCatRefreshError(
        err instanceof Error ? err.message : "Không thể tải lại danh sách danh mục.",
      );
    }
  }, [onChanged]);

  // D6-01 & D6-04A: Auto-lookup restored locked UPDATE_CATEGORY once on mount
  useEffect(() => {
    if (
      !canManage ||
      !catRecovery ||
      !catRecovery.state.requestKey ||
      !isLockedStatus(catRecovery.state.status) ||
      catRecovery.state.status === "CORRUPTED_RECOVERY_LOCKED" ||
      catRecovery.state.status === "SUBMITTING"
    ) {
      return;
    }
    const dedupKey = `${tenantId}:${userId}:UPDATE_CATEGORY:${catRecovery.state.requestKey}`;
    if (autoLookedUpKeysRef.current.has(dedupKey)) {
      return;
    }
    autoLookedUpKeysRef.current.add(dedupKey);
    const ctx = {
      tenantId,
      userId,
      operationType: "UPDATE_CATEGORY",
      resourceScopeId: catRecovery.scope,
    };
    let mounted = true;
    void lookupProductOperation("UPDATE_CATEGORY", catRecovery.state.requestKey)
      .then(async (lookup) => {
        if (!mounted) return;
        const next = onLookupResult(catRecovery.state, lookup);
        inflightRecoveryStore.saveState(ctx, next);
        if (next.status === "RESOLVED_SUCCEEDED") {
          setCatRecovery(null);
          onNotify("Thao tác danh mục trước đó đã được xác nhận hoàn tất.");
          await safeRefresh();
        } else if (next.status === "REJECTED_EDITABLE") {
          setCatRecovery(null);
          setValidationError(next.errorMessage || "Thao tác danh mục đã bị từ chối.");
        } else {
          setCatRecovery({ categoryId: catRecovery.categoryId, scope: catRecovery.scope, state: next });
        }
      })
      .catch(() => {
        // Keep locked state safely if lookup fails
      });
    return () => {
      mounted = false;
    };
  }, [canManage, catRecovery, onNotify, safeRefresh, tenantId, userId]);

  const anyBusy = createSub.isSubmitting || catBusy;

  async function handleCreate(event: FormEvent) {
    event.preventDefault();
    if (!canManage || anyBusy || createSub.isLocked) return;
    const check = validateCategoryName(newName);
    if (check.error || !check.value) {
      setValidationError(check.error ?? "Tên danh mục không hợp lệ.");
      return;
    }
    setValidationError("");
    await createSub.submit(
      { categoryName: check.value },
      `Tạo danh mục ${check.value}`,
      (key, payload) => createCategory((payload as { categoryName: string }).categoryName, key),
    );
  }

  async function runCategoryUpdateOp(
    cat: CategoryRecord,
    canonicalPayload: CategoryUpdateCanonical,
    summaryLabel: string,
    successMessage: string,
    clearEditorOnSuccess: boolean,
  ) {
    if (!canManage || anyBusy) return;
    const scope = `cat-${cat.categoryId}`;
    const ctx = {
      tenantId,
      userId,
      operationType: "UPDATE_CATEGORY",
      resourceScopeId: scope,
    };
    if (catRecovery && catRecovery.categoryId === cat.categoryId && isLockedStatus(catRecovery.state.status)) {
      return;
    }

    setValidationError("");
    setCatRefreshError(null);
    const started = inflightRecoveryStore.startSubmission(ctx, canonicalPayload, summaryLabel);
    if (!started.started || !started.state.requestKey) {
      setCatRecovery({ categoryId: cat.categoryId, scope, state: started.state });
      return;
    }

    setCatBusy(true);
    let succeeded = false;
    try {
      const payload = started.state.canonicalPayload as CategoryUpdateCanonical;
      if (payload.action === "update") {
        await renameCategory(payload.categoryId, payload.categoryName, started.state.requestKey);
      } else {
        await toggleCategoryStatus(payload.categoryId, payload.action, started.state.requestKey);
      }
      inflightRecoveryStore.saveState(ctx, onSucceeded(started.state));
      setCatRecovery(null);
      succeeded = true;
    } catch (err) {
      const next =
        err instanceof ApiError
          ? applyApiRejectionOutcome(started.state, err.rejectionClass, err.message, err.code, err.status)
          : applyApiRejectionOutcome(
              started.state,
              "TRANSIENT_OR_UNCERTAIN",
              "Không thể cập nhật danh mục. Giữ nguyên khóa thao tác.",
            );
      inflightRecoveryStore.saveState(ctx, next);
      if (isLockedStatus(next.status)) {
        setCatRecovery({ categoryId: cat.categoryId, scope, state: next });
        if (next.requestKey && (next.status === "CONFLICT_LOCKED" || next.status === "UNCERTAIN_LOCKED")) {
          autoLookedUpKeysRef.current.add(`${tenantId}:${userId}:UPDATE_CATEGORY:${next.requestKey}`);
          try {
            const lookup = await lookupProductOperation("UPDATE_CATEGORY", next.requestKey);
            const reconciled = onLookupResult(next, lookup);
            inflightRecoveryStore.saveState(ctx, reconciled);
            if (reconciled.status === "RESOLVED_SUCCEEDED") {
              setCatRecovery(null);
              succeeded = true;
            } else if (reconciled.status === "REJECTED_EDITABLE") {
              setCatRecovery(null);
              setValidationError(reconciled.errorMessage || "Thao tác danh mục bị từ chối.");
            } else {
              setCatRecovery({ categoryId: cat.categoryId, scope, state: reconciled });
            }
          } catch {
            // keep locked
          }
        }
      } else {
        setValidationError(next.errorMessage || "Không thể cập nhật danh mục.");
      }
    } finally {
      setCatBusy(false);
    }

    if (succeeded) {
      if (clearEditorOnSuccess) {
        setEditingId(null);
        setEditingName("");
      }
      onNotify(successMessage);
      await safeRefresh();
    }
  }

  async function handleRename(categoryId: string) {
    const cat = categories.find((c) => c.categoryId === categoryId);
    if (!cat || !canManage || anyBusy) return;
    const check = validateCategoryName(editingName);
    if (check.error || !check.value) {
      setValidationError(check.error ?? "Tên danh mục không hợp lệ.");
      return;
    }
    await runCategoryUpdateOp(
      cat,
      { action: "update", categoryId: cat.categoryId, categoryName: check.value },
      `Đổi tên danh mục ${check.value}`,
      "Đã đổi tên danh mục.",
      true,
    );
  }

  async function handleToggle(cat: CategoryRecord) {
    const targetAction = cat.status === "ACTIVE" ? "deactivate" : "activate";
    await runCategoryUpdateOp(
      cat,
      { action: targetAction, categoryId: cat.categoryId },
      `${targetAction === "deactivate" ? "Ngừng dùng" : "Kích hoạt"} ${cat.categoryName}`,
      targetAction === "deactivate"
        ? `Đã ngừng sử dụng danh mục "${cat.categoryName}".`
        : `Đã kích hoạt lại danh mục "${cat.categoryName}".`,
      false,
    );
  }

  async function handleCheckCatRecovery() {
    if (!catRecovery || !catRecovery.state.requestKey || catBusy) return;
    const ctx = {
      tenantId,
      userId,
      operationType: "UPDATE_CATEGORY",
      resourceScopeId: catRecovery.scope,
    };
    setCatBusy(true);
    let succeeded = false;
    try {
      const lookup = await lookupProductOperation("UPDATE_CATEGORY", catRecovery.state.requestKey);
      const next = onLookupResult(catRecovery.state, lookup);
      inflightRecoveryStore.saveState(ctx, next);
      if (next.status === "RESOLVED_SUCCEEDED") {
        setCatRecovery(null);
        succeeded = true;
      } else if (next.status === "REJECTED_EDITABLE") {
        setCatRecovery(null);
        setValidationError(next.errorMessage || "Thao tác đã bị từ chối.");
      } else {
        setCatRecovery({ ...catRecovery, state: next });
      }
    } catch (err) {
      setValidationError(err instanceof Error ? err.message : "Chưa kiểm tra được kết quả.");
    } finally {
      setCatBusy(false);
    }

    if (succeeded) {
      setEditingId(null);
      setEditingName("");
      onNotify("Đã xác nhận cập nhật danh mục.");
      await safeRefresh();
    }
  }

  async function handleRetryCatRecovery() {
    if (
      !catRecovery ||
      catRecovery.state.status !== "UNCERTAIN_LOCKED" ||
      !catRecovery.state.requestKey ||
      catRecovery.state.canonicalPayload === null ||
      catBusy
    ) {
      return;
    }
    const ctx = {
      tenantId,
      userId,
      operationType: "UPDATE_CATEGORY",
      resourceScopeId: catRecovery.scope,
    };
    const retrying = retryUnchangedSubmit(catRecovery.state);
    inflightRecoveryStore.saveState(ctx, retrying);
    setCatBusy(true);
    setCatRefreshError(null);
    let succeeded = false;
    try {
      // D6-04C: Always replay stored canonicalPayload, never live form state or opposite action
      const payload = retrying.canonicalPayload as CategoryUpdateCanonical;
      if (payload.action === "update" || payload.categoryName) {
        await renameCategory(
          payload.categoryId || catRecovery.categoryId,
          payload.categoryName!,
          retrying.requestKey!,
        );
      } else {
        await toggleCategoryStatus(
          payload.categoryId || catRecovery.categoryId,
          payload.action === "deactivate" ? "deactivate" : "activate",
          retrying.requestKey!,
        );
      }
      inflightRecoveryStore.saveState(ctx, onSucceeded(retrying));
      setCatRecovery(null);
      succeeded = true;
    } catch (err) {
      const next =
        err instanceof ApiError
          ? applyApiRejectionOutcome(retrying, err.rejectionClass, err.message, err.code, err.status)
          : applyApiRejectionOutcome(retrying, "TRANSIENT_OR_UNCERTAIN", "Thử lại chưa thành công.");
      inflightRecoveryStore.saveState(ctx, next);
      setCatRecovery(next.status === "REJECTED_EDITABLE" ? null : { ...catRecovery, state: next });
      if (next.status === "REJECTED_EDITABLE") {
        setValidationError(next.errorMessage || "Thao tác bị từ chối dứt điểm.");
      }
    } finally {
      setCatBusy(false);
    }

    if (succeeded) {
      setEditingId(null);
      setEditingName("");
      onNotify("Đã cập nhật danh mục.");
      await safeRefresh();
    }
  }

  return (
    <Modal title="Quản lý danh mục sản phẩm" onClose={onClose} wide>
      <div className="stack">
        {canManage && (
          <form className="row wrap" onSubmit={handleCreate} style={{ alignItems: "flex-end" }}>
            <div style={{ flex: 1, minWidth: 220 }}>
              <Field
                label="Tên danh mục mới"
                value={newName}
                disabled={!createSub.canEditInputs || anyBusy}
                onChange={(e) => {
                  createSub.markEdited();
                  setNewName(e.target.value);
                }}
                placeholder="Ví dụ: Đồ uống, Gia vị..."
                maxLength={170}
              />
            </div>
            <Button type="submit" disabled={!createSub.canEdit || anyBusy}>
              {createSub.isSubmitting ? "Đang lưu..." : "+ Thêm danh mục"}
            </Button>
          </form>
        )}

        {validationError && (
          <div role="alert" style={{ background: "#fef2f2", padding: 10, borderRadius: 8 }}>
            <span className="form-error">{validationError}</span>
          </div>
        )}

        {(createSub.state.status !== "IDLE" && createSub.state.status !== "RESOLVED_SUCCEEDED") ||
        createSub.refreshError ? (
          <RecoveryBanner
            state={createSub.state}
            storageWarning={createSub.storageWarning}
            refreshError={createSub.refreshError}
            busy={createSub.isBusy}
            onCheckStatus={() => void createSub.checkStatus()}
            onRetryUnchanged={() =>
              void createSub.retryUncertain((key, payload) =>
                createCategory((payload as { categoryName: string }).categoryName, key),
              )
            }
            onVerifyReentered={() => {
              const check = validateCategoryName(newName);
              if (check.value) createSub.verifyMissingPayload({ categoryName: check.value });
            }}
            onRetryRefresh={() => void safeRefresh()}
          />
        ) : null}

        {(catRecovery || catRefreshError) && (
          <RecoveryBanner
            state={
              catRecovery?.state ?? {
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
            refreshError={catRefreshError}
            busy={catBusy}
            onCheckStatus={() => void handleCheckCatRecovery()}
            onRetryUnchanged={() => void handleRetryCatRecovery()}
            onVerifyReentered={() => {
              if (!catRecovery) return;
              const ctx = {
                tenantId,
                userId,
                operationType: "UPDATE_CATEGORY",
                resourceScopeId: catRecovery.scope,
              };
              const check = validateCategoryName(editingName);
              const candidates: CategoryUpdateCanonical[] = [
                ...(check.value
                  ? ([
                      {
                        action: "update",
                        categoryId: catRecovery.categoryId,
                        categoryName: check.value,
                      },
                    ] as CategoryUpdateCanonical[])
                  : []),
                { action: "deactivate", categoryId: catRecovery.categoryId },
                { action: "activate", categoryId: catRecovery.categoryId },
              ];
              for (const candidate of candidates) {
                const verified = verifyReenteredPayloadForMissingRecovery(catRecovery.state, candidate);
                if (verified.status === "UNCERTAIN_LOCKED") {
                  inflightRecoveryStore.saveState(ctx, verified);
                  setCatRecovery({ ...catRecovery, state: verified });
                  return;
                }
              }
              const failed = verifyReenteredPayloadForMissingRecovery(
                catRecovery.state,
                check.value
                  ? { action: "update", categoryId: catRecovery.categoryId, categoryName: check.value }
                  : { categoryId: catRecovery.categoryId },
              );
              inflightRecoveryStore.saveState(ctx, failed);
              setCatRecovery({ ...catRecovery, state: failed });
            }}
            onRetryRefresh={() => void safeRefresh()}
          />
        )}

        {categories.length === 0 ? (
          <EmptyState text="Chưa có danh mục nào trong hộ kinh doanh." />
        ) : (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Tên danh mục</th>
                  <th>Trạng thái</th>
                  {canManage && <th>Thao tác</th>}
                </tr>
              </thead>
              <tbody>
                {categories.map((cat) => {
                  const rowLocked =
                    catRecovery !== null &&
                    catRecovery.categoryId === cat.categoryId &&
                    isLockedStatus(catRecovery.state.status);
                  const rowMissingPayload =
                    rowLocked && catRecovery?.state.status === "RECOVERY_PAYLOAD_MISSING";
                  return (
                    <tr key={cat.categoryId}>
                      <td>
                        {editingId === cat.categoryId ? (
                          <input
                            aria-label="Sửa tên danh mục"
                            value={editingName}
                            disabled={anyBusy || (rowLocked && !rowMissingPayload)}
                            onChange={(e) => setEditingName(e.target.value)}
                            style={{
                              border: "1px solid var(--line)",
                              borderRadius: 6,
                              padding: "6px 10px",
                              width: "100%",
                            }}
                          />
                        ) : (
                          <strong>{cat.categoryName}</strong>
                        )}
                      </td>
                      <td>
                        <Badge tone={cat.status === "ACTIVE" ? "green" : "gray"}>
                          {cat.status === "ACTIVE" ? "Đang dùng" : "Ngừng dùng"}
                        </Badge>
                      </td>
                      {canManage && (
                        <td>
                          <div className="table-actions">
                            {editingId === cat.categoryId ? (
                              <>
                                <button
                                  type="button"
                                  disabled={anyBusy || rowLocked}
                                  onClick={() => void handleRename(cat.categoryId)}
                                >
                                  Lưu
                                </button>
                                <button
                                  type="button"
                                  disabled={rowLocked && !rowMissingPayload}
                                  onClick={() => {
                                    setEditingId(null);
                                    setEditingName("");
                                  }}
                                >
                                  Hủy
                                </button>
                              </>
                            ) : (
                              <>
                                <button
                                  type="button"
                                  disabled={anyBusy || (rowLocked && !rowMissingPayload)}
                                  onClick={() => {
                                    setEditingId(cat.categoryId);
                                    setEditingName(cat.categoryName);
                                    setValidationError("");
                                  }}
                                >
                                  Đổi tên
                                </button>
                                <button
                                  type="button"
                                  disabled={anyBusy || rowLocked}
                                  onClick={() => void handleToggle(cat)}
                                >
                                  {cat.status === "ACTIVE" ? "Ngừng dùng" : "Kích hoạt lại"}
                                </button>
                              </>
                            )}
                          </div>
                        </td>
                      )}
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </Modal>
  );
}
