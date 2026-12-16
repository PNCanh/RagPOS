import type { OperationStatusView, RejectionClass } from "../types/product-inventory.ts";

export interface StorageLike {
  length?: number;
  key?(index: number): string | null;
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem(key: string): void;
}

export type SubmissionStatus =
  | "IDLE"
  | "SUBMITTING"
  | "REJECTED_EDITABLE"
  | "UNCERTAIN_LOCKED"
  | "CONFLICT_LOCKED"
  | "RECOVERY_PAYLOAD_MISSING"
  | "CORRUPTED_RECOVERY_LOCKED"
  | "SESSION_EXPIRED_UNCERTAIN"
  | "PERMISSION_REVOKED_UNCERTAIN"
  | "RESOLVED_SUCCEEDED";

export interface SubmissionState {
  status: SubmissionStatus;
  requestKey: string | null;
  canonicalPayload: unknown | null;
  payloadHash: string | null;
  summaryLabel: string | null;
  errorMessage: string | null;
  errorCode: string | null;
  lastLookupStatus: OperationStatusView["status"] | null;
}

export interface InflightRecoveryRecord {
  schemaVersion: number;
  tenantId: string;
  userId: string;
  operationType: string;
  resourceScopeId: string | null;
  requestKey: string;
  payloadHash: string;
  canonicalPayload: unknown | null;
  summaryLabel: string;
  startedAt: string;
  status:
    | "SUBMITTING"
    | "UNCERTAIN_LOCKED"
    | "CONFLICT_LOCKED"
    | "RECOVERY_PAYLOAD_MISSING"
    | "SESSION_EXPIRED_UNCERTAIN"
    | "PERMISSION_REVOKED_UNCERTAIN";
  lastErrorMessage?: string | null;
}

export interface RecoveryContextKey {
  tenantId: string;
  userId: string;
  operationType: string;
  resourceScopeId?: string | null;
}

const STORAGE_PREFIX = "ragpos:inflight-op:";
const SENSITIVE_KEYS = new Set([
  "authorization",
  "cookie",
  "set-cookie",
  "token",
  "accesstoken",
  "refreshtoken",
  "password",
  "pin",
  "secret",
]);

function defaultSessionStorage(): StorageLike | null {
  if (typeof window !== "undefined") {
    try {
      return window.sessionStorage ?? null;
    } catch {
      return null;
    }
  }
  return null;
}

export function defaultGenerateKey(): string {
  if (typeof globalThis.crypto !== "undefined" && typeof globalThis.crypto.randomUUID === "function") {
    return globalThis.crypto.randomUUID();
  }
  return `op-${Date.now()}-${Math.random().toString(36).slice(2, 11)}`;
}

export function buildRecoveryStorageKey(
  tenantId: string,
  userId: string,
  operationType: string,
  resourceScopeId?: string | null,
): string {
  const scope = resourceScopeId && resourceScopeId.trim() ? resourceScopeId.trim() : "global";
  return `${STORAGE_PREFIX}${tenantId}:${userId}:${operationType}:${scope}`;
}

export function sanitizeCanonicalPayload(value: unknown): unknown {
  if (value === null || value === undefined) return value ?? null;
  if (Array.isArray(value)) {
    return value.map((item) => sanitizeCanonicalPayload(item));
  }
  if (typeof value === "object") {
    const out: Record<string, unknown> = {};
    for (const key of Object.keys(value as Record<string, unknown>).sort()) {
      if (SENSITIVE_KEYS.has(key.toLowerCase())) continue;
      const v = (value as Record<string, unknown>)[key];
      if (v === undefined) continue;
      out[key] = sanitizeCanonicalPayload(v);
    }
    return out;
  }
  return value;
}

export function canonicalStringify(value: unknown): string {
  const sanitized = sanitizeCanonicalPayload(value);
  return JSON.stringify(sanitized);
}

export function canonicalHash(value: unknown): string {
  const serialized = canonicalStringify(value) ?? "null";
  let h1 = 0xdeadbeef ^ serialized.length;
  let h2 = 0x41c6ce57 ^ serialized.length;
  for (let i = 0; i < serialized.length; i++) {
    const ch = serialized.charCodeAt(i);
    h1 = Math.imul(h1 ^ ch, 2654435761);
    h2 = Math.imul(h2 ^ ch, 1597334677);
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909);
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909);
  return `v1-${(h2 >>> 0).toString(16).padStart(8, "0")}${(h1 >>> 0).toString(16).padStart(8, "0")}`;
}

export function createInitialSubmissionState(): SubmissionState {
  return {
    status: "IDLE",
    requestKey: null,
    canonicalPayload: null,
    payloadHash: null,
    summaryLabel: null,
    errorMessage: null,
    errorCode: null,
    lastLookupStatus: null,
  };
}

export function isLockedStatus(status: SubmissionStatus): boolean {
  return (
    status === "SUBMITTING" ||
    status === "UNCERTAIN_LOCKED" ||
    status === "CONFLICT_LOCKED" ||
    status === "RECOVERY_PAYLOAD_MISSING" ||
    status === "CORRUPTED_RECOVERY_LOCKED" ||
    status === "SESSION_EXPIRED_UNCERTAIN" ||
    status === "PERMISSION_REVOKED_UNCERTAIN"
  );
}

export function canEditForm(state: SubmissionState): boolean {
  return (
    state.status === "IDLE" ||
    state.status === "REJECTED_EDITABLE" ||
    state.status === "RESOLVED_SUCCEEDED"
  );
}

export function canEditFormInputs(state: SubmissionState): boolean {
  return canEditForm(state) || state.status === "RECOVERY_PAYLOAD_MISSING";
}

export function beginSubmit(
  state: SubmissionState,
  generateKey: () => string,
  canonicalPayload: unknown,
  payloadHash: string,
  summaryLabel = "",
): SubmissionState {
  if (isLockedStatus(state.status)) {
    // Freeze active requestKey & payload while locked or already submitting.
    return state;
  }
  const cleanPayload = sanitizeCanonicalPayload(canonicalPayload);
  return {
    status: "SUBMITTING",
    requestKey: generateKey(),
    canonicalPayload: cleanPayload,
    payloadHash,
    summaryLabel: summaryLabel || null,
    errorMessage: null,
    errorCode: null,
    lastLookupStatus: null,
  };
}

export function retryUnchangedSubmit(state: SubmissionState): SubmissionState {
  if (state.status !== "UNCERTAIN_LOCKED" || !state.requestKey || state.canonicalPayload === null) {
    return state;
  }
  return {
    ...state,
    status: "SUBMITTING",
    errorMessage: null,
    errorCode: null,
  };
}

export function onSucceeded(state: SubmissionState): SubmissionState {
  return {
    ...state,
    status: "RESOLVED_SUCCEEDED",
    errorMessage: null,
    errorCode: null,
    lastLookupStatus: "SUCCEEDED",
  };
}

export function onDefinitiveBusinessReject(
  state: SubmissionState,
  errorMessage: string,
  errorCode: string | null = null,
): SubmissionState {
  return {
    ...state,
    status: "REJECTED_EDITABLE",
    errorMessage,
    errorCode,
    lastLookupStatus: "FAILED",
  };
}

export function onIdempotencyConflict(
  state: SubmissionState,
  errorMessage = "Nội dung gửi lại không khớp thao tác ban đầu. Đang kiểm tra trạng thái gốc.",
): SubmissionState {
  if (!state.requestKey) {
    return onUncertainOrTransientError(state, errorMessage, "IDEMPOTENCY_CONFLICT");
  }
  return {
    ...state,
    status: "CONFLICT_LOCKED",
    errorMessage,
    errorCode: "IDEMPOTENCY_CONFLICT",
  };
}

export function onUncertainOrTransientError(
  state: SubmissionState,
  errorMessage = "Chưa xác định được kết quả thao tác. Vui lòng kiểm tra kết quả hoặc thử lại đúng lệnh cũ.",
  errorCode: string | null = null,
): SubmissionState {
  return {
    ...state,
    status: "UNCERTAIN_LOCKED",
    errorMessage,
    errorCode,
  };
}

export function onSessionExpiredWhileUncertain(
  state: SubmissionState,
  errorMessage = "Phiên đăng nhập đã hết hạn trong khi thao tác chưa xác định kết quả. Vui lòng đăng nhập lại cùng tài khoản để kiểm tra.",
): SubmissionState {
  return {
    ...state,
    status: "SESSION_EXPIRED_UNCERTAIN",
    errorMessage,
    errorCode: "SESSION_EXPIRED",
  };
}

export function onPermissionRevokedWhileUncertain(
  state: SubmissionState,
  errorMessage = "Quyền thực hiện thao tác đã thay đổi trong khi lệnh trước chưa rõ kết quả.",
): SubmissionState {
  return {
    ...state,
    status: "PERMISSION_REVOKED_UNCERTAIN",
    errorMessage,
    errorCode: "PERMISSION_DENIED",
  };
}

export function onSessionOrPermissionRestored(state: SubmissionState): SubmissionState {
  if (
    state.status !== "SESSION_EXPIRED_UNCERTAIN" &&
    state.status !== "PERMISSION_REVOKED_UNCERTAIN"
  ) {
    return state;
  }
  if (
    !state.requestKey ||
    !state.payloadHash ||
    state.canonicalPayload === null ||
    canonicalHash(state.canonicalPayload) !== state.payloadHash
  ) {
    return {
      ...state,
      status: "RECOVERY_PAYLOAD_MISSING",
      errorMessage: "Thiếu dữ liệu thao tác gốc. Nhập lại đúng nội dung hoặc kiểm tra trạng thái thao tác.",
    };
  }
  return {
    ...state,
    status: "UNCERTAIN_LOCKED",
    errorMessage: null,
    errorCode: null,
  };
}

export function onLookupResult(
  state: SubmissionState,
  lookup: OperationStatusView,
): SubmissionState {
  if (state.requestKey && lookup.requestKey && lookup.requestKey !== state.requestKey) {
    return state;
  }
  if (lookup.status === "SUCCEEDED") {
    return {
      ...state,
      status: "RESOLVED_SUCCEEDED",
      errorMessage: null,
      errorCode: null,
      lastLookupStatus: "SUCCEEDED",
    };
  }
  if (lookup.status === "FAILED" && lookup.rejectionClass === "DEFINITIVE_BUSINESS_REJECTION") {
    return {
      ...state,
      status: "REJECTED_EDITABLE",
      errorMessage:
        lookup.errorMessage || "Thao tác ban đầu đã bị từ chối dứt điểm. Bạn có thể chỉnh sửa và gửi lại.",
      errorCode: lookup.errorCode,
      lastLookupStatus: "FAILED",
    };
  }
  const nextStatus: SubmissionStatus =
    state.status === "CONFLICT_LOCKED" ||
    state.status === "RECOVERY_PAYLOAD_MISSING" ||
    state.status === "CORRUPTED_RECOVERY_LOCKED"
      ? state.status
      : "UNCERTAIN_LOCKED";
  return {
    ...state,
    status: nextStatus,
    lastLookupStatus: lookup.status,
    errorCode: lookup.errorCode ?? state.errorCode,
    errorMessage:
      lookup.status === "PROCESSING"
        ? "Hệ thống vẫn đang xử lý thao tác gốc. Vui lòng kiểm tra lại sau."
        : lookup.status === "NEEDS_RECONCILIATION"
          ? "Thao tác đang cần đối chiếu thủ công (NEEDS_RECONCILIATION). Giữ nguyên khóa; vui lòng kiểm tra danh sách hoặc sổ kho."
          : lookup.status === "NOT_FOUND"
            ? "Chưa ghi nhận thao tác hoàn tất trên máy chủ. Không đổi khóa; hãy thử lại đúng lệnh cũ."
            : lookup.errorMessage ||
              (lookup.status === "FAILED"
                ? "Thao tác trả về FAILED nhưng chưa đủ bằng chứng kết thúc dứt điểm. Vui lòng kiểm tra lại trước khi gửi mới."
                : state.errorMessage),
  };
}

export function onFormEdited(state: SubmissionState): SubmissionState {
  if (!canEditForm(state)) {
    return state;
  }
  return createInitialSubmissionState();
}

export function restoreFromRecoveryRecord(record: InflightRecoveryRecord): SubmissionState {
  const hasPayload = record.canonicalPayload !== null && record.canonicalPayload !== undefined;
  const hashMatches = hasPayload && canonicalHash(record.canonicalPayload) === record.payloadHash;
  if (!hasPayload || !hashMatches) {
    return {
      status: "RECOVERY_PAYLOAD_MISSING",
      requestKey: record.requestKey,
      canonicalPayload: null,
      payloadHash: record.payloadHash,
      summaryLabel: record.summaryLabel,
      errorMessage:
        "Không tìm thấy đầy đủ nội dung thao tác trước đó. Vui lòng kiểm tra trạng thái hoặc nhập lại đúng nội dung để đối chiếu hash.",
      errorCode: null,
      lastLookupStatus: null,
    };
  }

  let restoredStatus: SubmissionStatus = "UNCERTAIN_LOCKED";
  if (
    record.status === "CONFLICT_LOCKED" ||
    record.status === "SESSION_EXPIRED_UNCERTAIN" ||
    record.status === "PERMISSION_REVOKED_UNCERTAIN" ||
    record.status === "RECOVERY_PAYLOAD_MISSING"
  ) {
    restoredStatus = record.status;
  }

  return {
    status: restoredStatus,
    requestKey: record.requestKey,
    canonicalPayload: record.canonicalPayload,
    payloadHash: record.payloadHash,
    summaryLabel: record.summaryLabel,
    errorMessage:
      record.lastErrorMessage ??
      "Phát hiện thao tác chưa xác định kết quả từ lần gửi trước. Đã khóa để chống gửi trùng.",
    errorCode: null,
    lastLookupStatus: null,
  };
}

export function verifyReenteredPayloadForMissingRecovery(
  state: SubmissionState,
  reenteredPayload: unknown,
): SubmissionState {
  if (state.status !== "RECOVERY_PAYLOAD_MISSING" || !state.payloadHash) {
    return state;
  }
  const cleanPayload = sanitizeCanonicalPayload(reenteredPayload);
  if (canonicalHash(cleanPayload) !== state.payloadHash) {
    return {
      ...state,
      errorMessage:
        "Nội dung nhập lại chưa khớp với thao tác gốc (sai hash). Không thể gửi lại bằng khóa này.",
    };
  }
  return {
    ...state,
    status: "UNCERTAIN_LOCKED",
    canonicalPayload: cleanPayload,
    errorMessage: "Đã đối chiếu đúng nội dung gốc. Bạn có thể kiểm tra kết quả hoặc thử lại đúng lệnh cũ.",
  };
}

export function applyApiRejectionOutcome(
  state: SubmissionState,
  rejectionClass: RejectionClass | undefined,
  message: string,
  code: string | null = null,
  httpStatus = 0,
): SubmissionState {
  if (rejectionClass === "DEFINITIVE_BUSINESS_REJECTION") {
    return onDefinitiveBusinessReject(state, message, code);
  }
  if (rejectionClass === "IDEMPOTENCY_CONFLICT") {
    return onIdempotencyConflict(state, message);
  }
  if (rejectionClass === "AUTH_OR_PERMISSION") {
    if (httpStatus === 401) {
      return onSessionExpiredWhileUncertain(state, message);
    }
    return onPermissionRevokedWhileUncertain(state, message);
  }
  return onUncertainOrTransientError(state, message, code);
}

const VALID_LOCKED_RECORD_STATUSES = new Set<string>([
  "SUBMITTING",
  "UNCERTAIN_LOCKED",
  "CONFLICT_LOCKED",
  "RECOVERY_PAYLOAD_MISSING",
  "SESSION_EXPIRED_UNCERTAIN",
  "PERMISSION_REVOKED_UNCERTAIN",
]);

function normalizeLegacyOperationMapping(
  operationType: string,
  resourceScopeId: string | null,
  canonicalPayload?: unknown,
): { operationType: string; resourceScopeId: string | null } | null {
  const payloadObj =
    canonicalPayload && typeof canonicalPayload === "object" && !Array.isArray(canonicalPayload)
      ? (canonicalPayload as Record<string, unknown>)
      : null;

  if (operationType === "DISCONTINUE_PRODUCT" || operationType === "REACTIVATE_PRODUCT") {
    const scope = resourceScopeId ?? "";
    const fromScope = scope.startsWith("discontinue-")
      ? scope.slice("discontinue-".length)
      : scope.startsWith("reactivate-")
        ? scope.slice("reactivate-".length)
        : null;
    const id = fromScope || (typeof payloadObj?.productId === "string" ? payloadObj.productId : null);
    if (!id) return null;
    return { operationType: "CHANGE_PRODUCT_STATUS", resourceScopeId: `status-${id}` };
  }

  if (
    operationType === "RENAME_CATEGORY" ||
    operationType === "ACTIVATE_CATEGORY" ||
    operationType === "DEACTIVATE_CATEGORY"
  ) {
    const scope = resourceScopeId ?? "";
    const fromScope = scope.startsWith("rename-")
      ? scope.slice("rename-".length)
      : scope.startsWith("toggle-")
        ? scope.slice("toggle-".length)
        : null;
    const id = fromScope || (typeof payloadObj?.categoryId === "string" ? payloadObj.categoryId : null);
    if (!id) return null;
    return { operationType: "UPDATE_CATEGORY", resourceScopeId: `cat-${id}` };
  }

  return null;
}

function legacyCandidateStorageKeys(ctx: RecoveryContextKey): { opType: string; scope: string; key: string }[] {
  const scope = ctx.resourceScopeId ?? "";
  const candidates: { opType: string; scope: string; key: string }[] = [];
  if (ctx.operationType === "CHANGE_PRODUCT_STATUS" && scope.startsWith("status-")) {
    const id = scope.slice("status-".length);
    for (const [op, sc] of [
      ["DISCONTINUE_PRODUCT", `discontinue-${id}`],
      ["REACTIVATE_PRODUCT", `reactivate-${id}`],
    ]) {
      candidates.push({
        opType: op,
        scope: sc,
        key: buildRecoveryStorageKey(ctx.tenantId, ctx.userId, op, sc),
      });
    }
  } else if (ctx.operationType === "UPDATE_CATEGORY" && scope.startsWith("cat-")) {
    const id = scope.slice("cat-".length);
    for (const [op, sc] of [
      ["RENAME_CATEGORY", `rename-${id}`],
      ["DEACTIVATE_CATEGORY", `toggle-${id}`],
      ["ACTIVATE_CATEGORY", `toggle-${id}`],
    ]) {
      candidates.push({
        opType: op,
        scope: sc,
        key: buildRecoveryStorageKey(ctx.tenantId, ctx.userId, op, sc),
      });
    }
  }
  return candidates;
}

function isValidRecoverySchema(
  parsed: unknown,
  ctx: RecoveryContextKey,
): parsed is InflightRecoveryRecord {
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return false;
  }
  const rec = parsed as Record<string, unknown>;
  const expectedScope = ctx.resourceScopeId && ctx.resourceScopeId.trim() ? ctx.resourceScopeId.trim() : null;
  const actualScope =
    typeof rec.resourceScopeId === "string" && rec.resourceScopeId.trim()
      ? rec.resourceScopeId.trim()
      : null;

  return (
    rec.schemaVersion === 1 &&
    rec.tenantId === ctx.tenantId &&
    rec.userId === ctx.userId &&
    rec.operationType === ctx.operationType &&
    actualScope === expectedScope &&
    typeof rec.requestKey === "string" &&
    rec.requestKey.trim().length > 0 &&
    rec.requestKey.length <= 128 &&
    typeof rec.payloadHash === "string" &&
    rec.payloadHash.trim().length > 0 &&
    typeof rec.status === "string" &&
    VALID_LOCKED_RECORD_STATUSES.has(rec.status)
  );
}

export interface ActiveRecoveryEntry {
  ctx: RecoveryContextKey;
  state: SubmissionState;
  corrupted: boolean;
  warningMessage: string | null;
}

export function createInflightRecoveryStore({
  storage = defaultSessionStorage(),
  generateKey = defaultGenerateKey,
  now = () => new Date().toISOString(),
}: {
  storage?: StorageLike | null;
  generateKey?: () => string;
  now?: () => string;
} = {}) {
  const memoryFallback = new Map<string, string>();
  const persistFailedKeys = new Set<string>();

  function writeRecordRaw(storageKey: string, json: string): { persisted: boolean; warningMessage: string | null } {
    memoryFallback.set(storageKey, json);
    if (!storage) {
      persistFailedKeys.add(storageKey);
      return {
        persisted: false,
        warningMessage: "Không truy cập được sessionStorage; giữ khóa khôi phục tạm trong tab hiện tại.",
      };
    }
    try {
      storage.setItem(storageKey, json);
      persistFailedKeys.delete(storageKey);
      return { persisted: true, warningMessage: null };
    } catch {
      persistFailedKeys.add(storageKey);
      return {
        persisted: false,
        warningMessage: "Không thể ghi sessionStorage; đã giữ khóa trong bộ nhớ phiên. Tránh tải lại trang trước khi kiểm tra kết quả.",
      };
    }
  }

  function removeRecordRaw(storageKey: string): void {
    memoryFallback.delete(storageKey);
    persistFailedKeys.delete(storageKey);
    try {
      storage?.removeItem(storageKey);
    } catch {
      // ignore remove error
    }
  }

  function readRawByKey(key: string): { raw: string | null; readError: boolean } {
    if (persistFailedKeys.has(key)) {
      return { raw: memoryFallback.get(key) ?? null, readError: false };
    }
    if (storage) {
      try {
        const raw = storage.getItem(key);
        if (raw === null) {
          memoryFallback.delete(key);
        }
        return { raw, readError: false };
      } catch {
        const mem = memoryFallback.get(key) ?? null;
        return { raw: mem, readError: mem === null };
      }
    }
    return { raw: memoryFallback.get(key) ?? null, readError: false };
  }

  function migrateLegacyRecordsForContext(ctx: RecoveryContextKey): {
    conflictOrCorrupted: boolean;
    salvagedRequestKey: string | null;
    warningMessage: string | null;
  } {
    const targetKey = buildRecoveryStorageKey(ctx.tenantId, ctx.userId, ctx.operationType, ctx.resourceScopeId);
    const existingTarget = readRawByKey(targetKey);
    const candidates = legacyCandidateStorageKeys(ctx);

    const legacyHits: {
      candidate: { opType: string; scope: string; key: string };
      raw: string | null;
      readError: boolean;
    }[] = [];

    for (const candidate of candidates) {
      const legacyRead = readRawByKey(candidate.key);
      if (legacyRead.readError) {
        return {
          conflictOrCorrupted: true,
          salvagedRequestKey: null,
          warningMessage:
            "Không đọc được dữ liệu khôi phục phiên cũ từ sessionStorage (CORRUPTED_RECOVERY_LOCKED). Đã khóa để tránh gửi trùng.",
        };
      }
      if (legacyRead.raw !== null) {
        legacyHits.push({ candidate, raw: legacyRead.raw, readError: false });
      }
    }

    if (existingTarget.readError) {
      return {
        conflictOrCorrupted: true,
        salvagedRequestKey: null,
        warningMessage:
          "Không đọc được dữ liệu khôi phục từ sessionStorage (CORRUPTED_RECOVERY_LOCKED). Đã khóa để tránh gửi trùng.",
      };
    }

    if (legacyHits.length === 0) {
      return { conflictOrCorrupted: false, salvagedRequestKey: null, warningMessage: null };
    }

    const extractSalvagedKey = (rawJson: string | null): string | null => {
      if (!rawJson) return null;
      try {
        const obj = JSON.parse(rawJson) as Record<string, unknown> | null;
        if (
          obj &&
          typeof obj === "object" &&
          typeof obj.requestKey === "string" &&
          obj.requestKey.trim().length > 0 &&
          obj.requestKey.length <= 128 &&
          obj.tenantId === ctx.tenantId &&
          obj.userId === ctx.userId
        ) {
          return obj.requestKey;
        }
      } catch {
        // corrupted JSON -> cannot salvage key safely
      }
      return null;
    };

    // If canonical record and legacy record(s) coexist OR multiple legacy records target same context:
    // lock safely without randomly dropping any operation or allocating a new key.
    if (existingTarget.raw !== null || legacyHits.length > 1) {
      const allKeys = new Set<string>();
      const targetKeySalvaged = extractSalvagedKey(existingTarget.raw);
      if (targetKeySalvaged) allKeys.add(targetKeySalvaged);
      for (const hit of legacyHits) {
        const k = extractSalvagedKey(hit.raw);
        if (k) allKeys.add(k);
      }
      return {
        conflictOrCorrupted: true,
        salvagedRequestKey: allKeys.size === 1 ? [...allKeys][0] : null,
        warningMessage:
          "Phát hiện nhiều bản ghi khôi phục cùng tài nguyên (kể cả bản cũ chưa xử lý). Đã khóa an toàn (CORRUPTED_RECOVERY_LOCKED) để đối chiếu thủ công.",
      };
    }

    const single = legacyHits[0];
    try {
      const parsed = JSON.parse(single.raw!) as unknown;
      const legacyCtx: RecoveryContextKey = {
        tenantId: ctx.tenantId,
        userId: ctx.userId,
        operationType: single.candidate.opType,
        resourceScopeId: single.candidate.scope,
      };
      if (!isValidRecoverySchema(parsed, legacyCtx)) {
        return {
          conflictOrCorrupted: true,
          salvagedRequestKey: extractSalvagedKey(single.raw),
          warningMessage:
            "Dữ liệu khôi phục phiên cũ không hợp lệ hoặc sai ngữ cảnh (CORRUPTED_RECOVERY_LOCKED). Giữ nguyên khóa an toàn.",
        };
      }
      const migrated: InflightRecoveryRecord = {
        ...parsed,
        operationType: ctx.operationType,
        resourceScopeId: ctx.resourceScopeId ?? null,
      };
      const writeRes = writeRecordRaw(targetKey, JSON.stringify(migrated));
      if (writeRes.persisted) {
        removeRecordRaw(single.candidate.key);
      }
      return { conflictOrCorrupted: false, salvagedRequestKey: null, warningMessage: null };
    } catch {
      return {
        conflictOrCorrupted: true,
        salvagedRequestKey: null,
        warningMessage:
          "Dữ liệu khôi phục phiên cũ bị hỏng JSON (CORRUPTED_RECOVERY_LOCKED). Giữ nguyên bản ghi cũ và khóa thao tác.",
      };
    }
  }

  function loadRecordResult(ctx: RecoveryContextKey): {
    record: InflightRecoveryRecord | null;
    corrupted: boolean;
    salvagedRequestKey: string | null;
    warningMessage: string | null;
  } {
    const legacyState = migrateLegacyRecordsForContext(ctx);
    if (legacyState.conflictOrCorrupted) {
      return {
        record: null,
        corrupted: true,
        salvagedRequestKey: legacyState.salvagedRequestKey,
        warningMessage: legacyState.warningMessage,
      };
    }
    const key = buildRecoveryStorageKey(ctx.tenantId, ctx.userId, ctx.operationType, ctx.resourceScopeId);
    const { raw, readError } = readRawByKey(key);
    if (readError) {
      return {
        record: null,
        corrupted: true,
        salvagedRequestKey: null,
        warningMessage:
          "Không đọc được dữ liệu khôi phục từ sessionStorage (CORRUPTED_RECOVERY_LOCKED). Đã khóa để tránh gửi trùng.",
      };
    }

    if (!raw) {
      return { record: null, corrupted: false, salvagedRequestKey: null, warningMessage: null };
    }
    try {
      const parsed = JSON.parse(raw) as unknown;
      if (!isValidRecoverySchema(parsed, ctx)) {
        const rec = parsed && typeof parsed === "object" ? (parsed as Record<string, unknown>) : null;
        const salvaged =
          rec &&
          typeof rec.requestKey === "string" &&
          rec.requestKey.trim().length > 0 &&
          rec.requestKey.length <= 128 &&
          rec.tenantId === ctx.tenantId &&
          rec.userId === ctx.userId
            ? rec.requestKey
            : null;
        return {
          record: null,
          corrupted: true,
          salvagedRequestKey: salvaged,
          warningMessage:
            "Dữ liệu khôi phục phiên không hợp lệ hoặc sai ngữ cảnh (CORRUPTED_RECOVERY_LOCKED). Vui lòng kiểm tra sổ/danh sách trước khi thao tác tiếp.",
        };
      }
      return { record: parsed, corrupted: false, salvagedRequestKey: null, warningMessage: null };
    } catch {
      return {
        record: null,
        corrupted: true,
        salvagedRequestKey: null,
        warningMessage:
          "Dữ liệu khôi phục phiên bị hỏng JSON (CORRUPTED_RECOVERY_LOCKED). Vui lòng kiểm tra trạng thái thực tế trước khi thao tác tiếp.",
      };
    }
  }

  function loadRecord(ctx: RecoveryContextKey): InflightRecoveryRecord | null {
    return loadRecordResult(ctx).record;
  }

  function persistFromState(ctx: RecoveryContextKey, state: SubmissionState): {
    persisted: boolean;
    warningMessage: string | null;
  } {
    const key = buildRecoveryStorageKey(ctx.tenantId, ctx.userId, ctx.operationType, ctx.resourceScopeId);
    if (!isLockedStatus(state.status)) {
      removeRecordRaw(key);
      return { persisted: true, warningMessage: null };
    }
    if (state.status === "CORRUPTED_RECOVERY_LOCKED") {
      // Never overwrite raw corrupted evidence with synthetic valid JSON
      return {
        persisted: !persistFailedKeys.has(key),
        warningMessage: state.errorMessage,
      };
    }
    const existing = loadRecord(ctx);
    const record: InflightRecoveryRecord = {
      schemaVersion: 1,
      tenantId: ctx.tenantId,
      userId: ctx.userId,
      operationType: ctx.operationType,
      resourceScopeId: ctx.resourceScopeId ?? null,
      requestKey: state.requestKey ?? existing?.requestKey ?? "",
      payloadHash: state.payloadHash ?? existing?.payloadHash ?? "",
      canonicalPayload: state.canonicalPayload,
      summaryLabel: state.summaryLabel ?? existing?.summaryLabel ?? "",
      startedAt: existing?.startedAt ?? now(),
      status: state.status as InflightRecoveryRecord["status"],
      lastErrorMessage: state.errorMessage,
    };
    return writeRecordRaw(key, JSON.stringify(record));
  }

  function restoreState(ctx: RecoveryContextKey): {
    state: SubmissionState;
    corrupted: boolean;
    warningMessage: string | null;
  } {
    const { record, corrupted, salvagedRequestKey, warningMessage } = loadRecordResult(ctx);
    if (corrupted) {
      return {
        state: {
          status: "CORRUPTED_RECOVERY_LOCKED",
          requestKey: salvagedRequestKey,
          canonicalPayload: null,
          payloadHash: null,
          summaryLabel: null,
          errorMessage: warningMessage,
          errorCode: "CORRUPTED_RECOVERY",
          lastLookupStatus: null,
        },
        corrupted: true,
        warningMessage,
      };
    }
    if (!record) {
      return {
        state: createInitialSubmissionState(),
        corrupted: false,
        warningMessage: null,
      };
    }
    return {
      state: restoreFromRecoveryRecord(record),
      corrupted: false,
      warningMessage: null,
    };
  }

  function listActiveForUser(tenantId: string, userId: string): ActiveRecoveryEntry[] {
    if (!tenantId || !userId) return [];
    const userPrefix = `${STORAGE_PREFIX}${tenantId}:${userId}:`;
    const candidateKeys = new Set<string>();
    for (const k of memoryFallback.keys()) {
      if (k.startsWith(userPrefix)) candidateKeys.add(k);
    }
    if (storage && typeof storage.length === "number" && typeof storage.key === "function") {
      try {
        for (let i = 0; i < storage.length; i++) {
          const k = storage.key(i);
          if (k && k.startsWith(userPrefix)) candidateKeys.add(k);
        }
      } catch {
        // ignore storage key iteration errors
      }
    }

    const results: ActiveRecoveryEntry[] = [];
    const seenContexts = new Set<string>();
    for (const key of candidateKeys) {
      const rest = key.slice(userPrefix.length);
      const colonIdx = rest.indexOf(":");
      if (colonIdx <= 0) continue;
      const rawOp = rest.slice(0, colonIdx);
      const rawScopePart = rest.slice(colonIdx + 1);
      const rawScope = rawScopePart === "global" ? null : rawScopePart;
      const { raw, readError } = readRawByKey(key);

      let parsedObj: unknown = null;
      if (raw) {
        try {
          parsedObj = JSON.parse(raw);
        } catch {
          parsedObj = null;
        }
      }

      const mapped = normalizeLegacyOperationMapping(
        rawOp,
        rawScope,
        parsedObj && typeof parsedObj === "object"
          ? (parsedObj as { canonicalPayload?: unknown }).canonicalPayload
          : null,
      );
      const ctx: RecoveryContextKey = mapped
        ? { tenantId, userId, operationType: mapped.operationType, resourceScopeId: mapped.resourceScopeId }
        : { tenantId, userId, operationType: rawOp, resourceScopeId: rawScope };

      const ctxSig = `${ctx.operationType}:${ctx.resourceScopeId ?? "global"}`;
      if (seenContexts.has(ctxSig)) continue;
      seenContexts.add(ctxSig);

      if (!readError && raw === null) continue;
      const restored = restoreState(ctx);
      if (isLockedStatus(restored.state.status)) {
        results.push({
          ctx,
          state: restored.state,
          corrupted: restored.corrupted,
          warningMessage: restored.warningMessage,
        });
      }
    }
    return results;
  }

  function startSubmission(
    ctx: RecoveryContextKey,
    payload: unknown,
    summaryLabel: string,
    currentState?: SubmissionState,
    customRequestKey?: string | null,
  ): {
    state: SubmissionState;
    started: boolean;
    persistedToStorage: boolean;
    warningMessage: string | null;
  } {
    const baseline =
      currentState && isLockedStatus(currentState.status)
        ? currentState
        : restoreState(ctx).state;
    if (isLockedStatus(baseline.status)) {
      return {
        state: baseline,
        started: false,
        persistedToStorage: !persistFailedKeys.has(
          buildRecoveryStorageKey(ctx.tenantId, ctx.userId, ctx.operationType, ctx.resourceScopeId),
        ),
        warningMessage:
          baseline.errorMessage ?? "Đang có thao tác chưa hoàn tất. Không thể tạo khóa hoặc gửi nội dung khác.",
      };
    }
    const cleanPayload = sanitizeCanonicalPayload(payload);
    const hash = canonicalHash(cleanPayload);
    const keyGenerator =
      customRequestKey && customRequestKey.trim()
        ? () => customRequestKey.trim()
        : generateKey;
    const next = beginSubmit(baseline, keyGenerator, cleanPayload, hash, summaryLabel);
    const persisted = persistFromState(ctx, next);
    return {
      state: next,
      started: true,
      persistedToStorage: persisted.persisted,
      warningMessage: persisted.warningMessage,
    };
  }

  function saveState(ctx: RecoveryContextKey, state: SubmissionState): SubmissionState {
    persistFromState(ctx, state);
    return state;
  }

  function clearCorrupted(ctx: RecoveryContextKey): void {
    const key = buildRecoveryStorageKey(ctx.tenantId, ctx.userId, ctx.operationType, ctx.resourceScopeId);
    removeRecordRaw(key);
  }

  return {
    loadRecord,
    loadRecordResult,
    restoreState,
    listActiveForUser,
    startSubmission,
    saveState,
    clearCorrupted,
  };
}

export const inflightRecoveryStore = createInflightRecoveryStore();
