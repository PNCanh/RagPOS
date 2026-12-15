import assert from "node:assert/strict";
import { describe, it } from "node:test";
import {
  beginSubmit,
  buildRecoveryStorageKey,
  canEditForm,
  canonicalHash,
  createInitialSubmissionState,
  createInflightRecoveryStore,
  isLockedStatus,
  onDefinitiveBusinessReject,
  onFormEdited,
  onIdempotencyConflict,
  onLookupResult,
  onPermissionRevokedWhileUncertain,
  onSessionExpiredWhileUncertain,
  onSessionOrPermissionRestored,
  onSucceeded,
  onUncertainOrTransientError,
  restoreFromRecoveryRecord,
  retryUnchangedSubmit,
  sanitizeCanonicalPayload,
  verifyReenteredPayloadForMissingRecovery,
  type StorageLike,
} from "../lib/submission-guard.ts";

function createMemoryStorage(): StorageLike {
  const map = new Map<string, string>();
  return {
    get length() {
      return map.size;
    },
    key: (index: number) => Array.from(map.keys())[index] ?? null,
    getItem: (k) => map.get(k) ?? null,
    setItem: (k, v) => {
      map.set(k, v);
    },
    removeItem: (k) => {
      map.delete(k);
    },
  };
}

describe("Plan 03 submission state machine (D5-01, D5-02)", () => {
  it("locks payload & refuses new key when uncertain error occurs, even if caller attempts new payload", () => {
    const payload = { sku: "SP1", productName: "Gạo", sellingPrice: 20000 };
    const hashA = canonicalHash(payload);
    let seq = 0;
    const nextKey = () => `key-${++seq}`;

    const s1 = beginSubmit(createInitialSubmissionState(), nextKey, payload, hashA, "Tạo Gạo");
    assert.equal(s1.status, "SUBMITTING");
    assert.equal(s1.requestKey, "key-1");

    // Double-click while SUBMITTING must not advance or generate key-2
    const doubleClick = beginSubmit(s1, nextKey, payload, hashA, "Tạo Gạo");
    assert.equal(doubleClick.requestKey, "key-1");
    assert.equal(seq, 1);

    // Timeout / lost response after backend commit -> UNCERTAIN_LOCKED
    const uncertain = onUncertainOrTransientError(s1, "Mất kết nối sau khi gửi");
    assert.equal(uncertain.status, "UNCERTAIN_LOCKED");
    assert.equal(canEditForm(uncertain), false);

    // User attempts to modify form or beginSubmit with changed payload -> MUST stay locked with key-1
    const editedBlocked = onFormEdited(uncertain);
    assert.equal(editedBlocked.status, "UNCERTAIN_LOCKED");
    assert.equal(editedBlocked.requestKey, "key-1");

    const changedPayload = { ...payload, productName: "Gạo ST25" };
    const newAttemptBlocked = beginSubmit(
      uncertain,
      nextKey,
      changedPayload,
      canonicalHash(changedPayload),
      "Tạo Gạo ST25",
    );
    assert.equal(newAttemptBlocked.status, "UNCERTAIN_LOCKED");
    assert.equal(newAttemptBlocked.requestKey, "key-1");
    assert.equal(newAttemptBlocked.payloadHash, hashA);
    assert.deepEqual(newAttemptBlocked.canonicalPayload, payload);
    assert.equal(seq, 1, "Must NEVER generate a second key while uncertain");

    // Retrying exact same payload keeps key-1
    const retrying = retryUnchangedSubmit(uncertain);
    assert.equal(retrying.status, "SUBMITTING");
    assert.equal(retrying.requestKey, "key-1");
    assert.deepEqual(retrying.canonicalPayload, payload);
  });

  it("lookup NOT_FOUND and PROCESSING keep lock and same key; only SUCCEEDED or terminal DEFINITIVE reject release lock", () => {
    const payload = { reasonCode: "NEW_PURCHASE", lines: [{ productId: "p1", quantity: 5 }] };
    const hash = canonicalHash(payload);
    let seq = 0;
    const nextKey = () => `key-${++seq}`;

    const uncertain = onUncertainOrTransientError(
      beginSubmit(createInitialSubmissionState(), nextKey, payload, hash),
      "Timeout",
    );

    const afterNotFound = onLookupResult(uncertain, {
      operationType: "STOCK_IN",
      requestKey: "key-1",
      status: "NOT_FOUND",
      resourceId: null,
      resourceCode: null,
      errorCode: null,
      rejectionClass: null,
      errorMessage: null,
      updatedAt: null,
    });
    assert.equal(afterNotFound.status, "UNCERTAIN_LOCKED");
    assert.equal(afterNotFound.requestKey, "key-1");

    const afterProcessing = onLookupResult(afterNotFound, {
      operationType: "STOCK_IN",
      requestKey: "key-1",
      status: "PROCESSING",
      resourceId: null,
      resourceCode: null,
      errorCode: null,
      rejectionClass: null,
      errorMessage: null,
      updatedAt: null,
    });
    assert.equal(afterProcessing.status, "UNCERTAIN_LOCKED");
    assert.equal(afterProcessing.requestKey, "key-1");

    // Failed WITHOUT definitive rejection class stays UNCERTAIN_LOCKED
    const afterTransientFailed = onLookupResult(afterProcessing, {
      operationType: "STOCK_IN",
      requestKey: "key-1",
      status: "FAILED",
      resourceId: null,
      resourceCode: null,
      errorCode: "INVENTORY_TIMEOUT",
      rejectionClass: "TRANSIENT_OR_UNCERTAIN",
      errorMessage: "Thao tác chưa hoàn tất",
      updatedAt: "2026-12-14T10:00:00Z",
    });
    assert.equal(afterTransientFailed.status, "UNCERTAIN_LOCKED");
    assert.equal(afterTransientFailed.requestKey, "key-1");

    // Lookup SUCCEEDED -> RESOLVED_SUCCEEDED
    const afterSuccess = onLookupResult(afterTransientFailed, {
      operationType: "STOCK_IN",
      requestKey: "key-1",
      status: "SUCCEEDED",
      resourceId: "v-1",
      resourceCode: "PN-001",
      errorCode: null,
      rejectionClass: null,
      errorMessage: null,
      updatedAt: "2026-12-14T10:01:00Z",
    });
    assert.equal(afterSuccess.status, "RESOLVED_SUCCEEDED");
    assert.equal(canEditForm(afterSuccess), true);

    // Direct DEFINITIVE_BUSINESS_REJECTION allows editing and starting new key
    const s2 = beginSubmit(createInitialSubmissionState(), nextKey, payload, hash);
    assert.equal(s2.requestKey, "key-2");
    const defRejected = onDefinitiveBusinessReject(s2, "Không đủ tồn khả dụng");
    assert.equal(defRejected.status, "REJECTED_EDITABLE");
    assert.equal(canEditForm(defRejected), true);

    const edited = onFormEdited(defRejected);
    assert.equal(edited.status, "IDLE");
    const s3 = beginSubmit(edited, nextKey, { ...payload, note: "retry" }, canonicalHash({ ...payload, note: "retry" }));
    assert.equal(s3.requestKey, "key-3");
  });

  it("D5-02: IDEMPOTENCY_CONFLICT enters CONFLICT_LOCKED with NO manual reset bypass, resolved only by lookup", () => {
    const payload = { expectedVersion: 1, productName: "A" };
    let seq = 0;
    const s1 = beginSubmit(createInitialSubmissionState(), () => `k-${++seq}`, payload, canonicalHash(payload));
    const conflict = onIdempotencyConflict(s1, "Nội dung gửi lại không khớp thao tác ban đầu.");
    assert.equal(conflict.status, "CONFLICT_LOCKED");
    assert.equal(conflict.requestKey, "k-1");
    assert.equal(canEditForm(conflict), false);

    // Cannot retry directly while CONFLICT_LOCKED
    const blockedRetry = retryUnchangedSubmit(conflict);
    assert.equal(blockedRetry.status, "CONFLICT_LOCKED");

    // Lookup NOT_FOUND keeps CONFLICT_LOCKED
    const afterNotFound = onLookupResult(conflict, {
      operationType: "UPDATE_PRODUCT",
      requestKey: "k-1",
      status: "NOT_FOUND",
      resourceId: null,
      resourceCode: null,
      errorCode: null,
      rejectionClass: null,
      errorMessage: null,
      updatedAt: null,
    });
    assert.equal(afterNotFound.status, "CONFLICT_LOCKED");

    // Lookup terminal DEFINITIVE_BUSINESS_REJECTION unlocks to REJECTED_EDITABLE
    const afterDefFailed = onLookupResult(afterNotFound, {
      operationType: "UPDATE_PRODUCT",
      requestKey: "k-1",
      status: "FAILED",
      resourceId: null,
      resourceCode: null,
      errorCode: "VERSION_CONFLICT",
      rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
      errorMessage: "Phiên bản sản phẩm đã cũ.",
      updatedAt: "2026-12-14T10:02:00Z",
    });
    assert.equal(afterDefFailed.status, "REJECTED_EDITABLE");

    // Same for SUCCEEDED -> RESOLVED_SUCCEEDED
    const conflict2 = onIdempotencyConflict(
      beginSubmit(createInitialSubmissionState(), () => `k-${++seq}`, payload, canonicalHash(payload)),
      "Conflict",
    );
    const resolvedSuccess = onLookupResult(conflict2, {
      operationType: "UPDATE_PRODUCT",
      requestKey: "k-2",
      status: "SUCCEEDED",
      resourceId: "p-1",
      resourceCode: "SP1",
      errorCode: null,
      rejectionClass: null,
      errorMessage: null,
      updatedAt: "2026-12-14T10:03:00Z",
    });
    assert.equal(resolvedSuccess.status, "RESOLVED_SUCCEEDED");
  });

  it("D5-04: recovery storage isolates tenant & user, persists safely, blocks auto-submit on reload, handles session/permission/missing-payload", () => {
    const storage = createMemoryStorage();
    let seq = 0;
    const store = createInflightRecoveryStore({
      storage,
      generateKey: () => `rec-key-${++seq}`,
    });

    const payload = {
      productName: "Nước cam",
      unitCode: "chai",
      sellingPrice: 12000,
      initialQuantity: 0,
      password: "secret-should-be-stripped",
      token: "Bearer abc",
    };
    const sanitized = sanitizeCanonicalPayload(payload);
    assert.equal("password" in (sanitized as Record<string, unknown>), false);
    assert.equal("token" in (sanitized as Record<string, unknown>), false);

    // Written ONLY on beginSubmit
    assert.equal(
      store.loadRecord({ tenantId: "t1", userId: "u1", operationType: "CREATE_PRODUCT", resourceScopeId: "global" }),
      null,
    );

    const ctx1 = { tenantId: "t1", userId: "u1", operationType: "CREATE_PRODUCT", resourceScopeId: null };
    assert.equal(
      buildRecoveryStorageKey("t1", "u1", "CREATE_PRODUCT", null),
      "ragpos:inflight-op:t1:u1:CREATE_PRODUCT:global",
    );

    const started = store.startSubmission(ctx1, payload, "Tạo Nước cam");
    assert.equal(started.state.status, "SUBMITTING");
    assert.equal(started.state.requestKey, "rec-key-1");

    // Different user / tenant NEVER sees u1's record
    assert.equal(store.loadRecord({ ...ctx1, userId: "u2" }), null);
    assert.equal(store.loadRecord({ ...ctx1, tenantId: "t2" }), null);

    // Reload while SUBMITTING restores as UNCERTAIN_LOCKED (NO auto-resend)
    const reloaded = store.restoreState(ctx1);
    assert.equal(reloaded.state.status, "UNCERTAIN_LOCKED");
    assert.equal(reloaded.state.requestKey, "rec-key-1");

    // Session expired & permission revoked states preserve requestKey
    const sExpired = store.saveState(ctx1, onSessionExpiredWhileUncertain(reloaded.state, "Hết phiên"));
    assert.equal(sExpired.status, "SESSION_EXPIRED_UNCERTAIN");
    assert.equal(sExpired.requestKey, "rec-key-1");

    const sRevoked = store.saveState(
      ctx1,
      onPermissionRevokedWhileUncertain(onSessionOrPermissionRestored(sExpired), "Thu hồi quyền"),
    );
    assert.equal(sRevoked.status, "PERMISSION_REVOKED_UNCERTAIN");
    assert.equal(sRevoked.requestKey, "rec-key-1");

    // Restoring permission transitions back to UNCERTAIN_LOCKED with same key
    const sRestored = store.saveState(ctx1, onSessionOrPermissionRestored(sRevoked));
    assert.equal(sRestored.status, "UNCERTAIN_LOCKED");
    assert.equal(sRestored.requestKey, "rec-key-1");

    // Missing payload -> RECOVERY_PAYLOAD_MISSING until exact matching payload re-entered
    const missingRecordState = restoreFromRecoveryRecord({
      schemaVersion: 1,
      tenantId: "t1",
      userId: "u1",
      operationType: "CREATE_PRODUCT",
      resourceScopeId: null,
      requestKey: "rec-key-1",
      payloadHash: canonicalHash(sanitized),
      canonicalPayload: null,
      summaryLabel: "Tạo Nước cam",
      startedAt: "2026-12-14T10:00:00Z",
      status: "UNCERTAIN_LOCKED",
    });
    assert.equal(missingRecordState.status, "RECOVERY_PAYLOAD_MISSING");

    const wrongReentry = verifyReenteredPayloadForMissingRecovery(missingRecordState, { productName: "Khác" });
    assert.equal(wrongReentry.status, "RECOVERY_PAYLOAD_MISSING");
    assert.ok(wrongReentry.errorMessage);

    const exactReentry = verifyReenteredPayloadForMissingRecovery(missingRecordState, sanitized);
    assert.equal(exactReentry.status, "UNCERTAIN_LOCKED");
    assert.equal(exactReentry.requestKey, "rec-key-1");

    // Terminal SUCCEEDED clears record
    store.saveState(ctx1, onSucceeded(exactReentry));
    assert.equal(store.loadRecord(ctx1), null);
  });

  it("D6-03: locks CORRUPTED_RECOVERY_LOCKED on invalid JSON, bad schema, mismatch metadata, or storage read errors without issuing a new key", () => {
    const baseCtx = { tenantId: "t1", userId: "u1", operationType: "STOCK_OUT", resourceScopeId: "drawer" };
    const storageKey = buildRecoveryStorageKey("t1", "u1", "STOCK_OUT", "drawer");

    // 1. Corrupt JSON string -> locked, NEVER generates new key
    const storage1 = createMemoryStorage();
    storage1.setItem(storageKey, "{corrupted-json");
    let seq1 = 0;
    const store1 = createInflightRecoveryStore({ storage: storage1, generateKey: () => `new-${++seq1}` });
    const restored1 = store1.restoreState(baseCtx);
    assert.equal(restored1.corrupted, true);
    assert.equal(restored1.state.status, "CORRUPTED_RECOVERY_LOCKED");
    assert.equal(isLockedStatus(restored1.state.status), true);
    assert.equal(canEditForm(restored1.state), false);
    const attempt1 = store1.startSubmission(baseCtx, { x: 1 }, "Phiếu xuất");
    assert.equal(attempt1.started, false);
    assert.equal(attempt1.state.status, "CORRUPTED_RECOVERY_LOCKED");
    assert.equal(seq1, 0, "Must NEVER allocate a new key when recovery record is corrupted");

    // 2. Valid JSON but invalid schema (missing payloadHash / invalid status / wrong schemaVersion)
    for (const badPayload of [
      JSON.stringify({ schemaVersion: 1, tenantId: "t1", userId: "u1", operationType: "STOCK_OUT", requestKey: "k1" }),
      JSON.stringify({
        schemaVersion: 99,
        tenantId: "t1",
        userId: "u1",
        operationType: "STOCK_OUT",
        resourceScopeId: "drawer",
        requestKey: "k1",
        payloadHash: "h1",
        status: "UNCERTAIN_LOCKED",
      }),
      JSON.stringify({
        schemaVersion: 1,
        tenantId: "t1",
        userId: "u1",
        operationType: "STOCK_OUT",
        resourceScopeId: "drawer",
        requestKey: "k1",
        payloadHash: "h1",
        status: "BOGUS_STATUS",
      }),
      JSON.stringify({
        schemaVersion: 1,
        tenantId: "t2", // mismatched tenantId!
        userId: "u1",
        operationType: "STOCK_OUT",
        resourceScopeId: "drawer",
        requestKey: "k1",
        payloadHash: "h1",
        status: "UNCERTAIN_LOCKED",
      }),
    ]) {
      const s = createMemoryStorage();
      s.setItem(storageKey, badPayload);
      let seqBad = 0;
      const st = createInflightRecoveryStore({ storage: s, generateKey: () => `bad-${++seqBad}` });
      const res = st.restoreState(baseCtx);
      assert.equal(res.state.status, "CORRUPTED_RECOVERY_LOCKED");
      const tryStart = st.startSubmission(baseCtx, { a: 1 }, "Test");
      assert.equal(tryStart.started, false);
      assert.equal(seqBad, 0);
    }

    // 3. storage.getItem throws -> treated as CORRUPTED_RECOVERY_LOCKED on restore, not IDLE
    let seqThrow = 0;
    const throwingReadStorage: StorageLike = {
      getItem: () => {
        throw new Error("SecurityError: storage denied");
      },
      setItem: () => {},
      removeItem: () => {},
    };
    const storeReadErr = createInflightRecoveryStore({
      storage: throwingReadStorage,
      generateKey: () => `err-${++seqThrow}`,
    });
    const errRes = storeReadErr.restoreState(baseCtx);
    assert.equal(errRes.corrupted, true);
    assert.equal(errRes.state.status, "CORRUPTED_RECOVERY_LOCKED");
    assert.equal(storeReadErr.startSubmission(baseCtx, { x: 1 }, "Test").started, false);
    assert.equal(seqThrow, 0);

    // 4. Clean storage where setItem throws -> falls back to in-memory key and preserves key across retries
    let seqQuota = 0;
    const quotaStorage: StorageLike = {
      getItem: () => null,
      setItem: () => {
        throw new Error("QuotaExceededError");
      },
      removeItem: () => {},
    };
    const storeQuota = createInflightRecoveryStore({
      storage: quotaStorage,
      generateKey: () => `mem-key-${++seqQuota}`,
    });
    const started = storeQuota.startSubmission(baseCtx, { lines: [{ productId: "p1", quantity: 1 }] }, "Phiếu xuất");
    assert.equal(started.started, true);
    assert.equal(started.persistedToStorage, false);
    assert.equal(started.state.requestKey, "mem-key-1");

    storeQuota.saveState(baseCtx, onUncertainOrTransientError(started.state, "Timeout"));
    const secondRead = storeQuota.restoreState(baseCtx);
    assert.equal(secondRead.state.status, "UNCERTAIN_LOCKED");
    assert.equal(secondRead.state.requestKey, "mem-key-1");
  });

  it("D6-01 & D6-04D: migrates legacy FE operation names cleanly without rotating requestKey or reading other users", () => {
    const storage = createMemoryStorage();
    const store = createInflightRecoveryStore({ storage, generateKey: () => "unused" });
    const legacyRecord = {
      schemaVersion: 1,
      tenantId: "t1",
      userId: "u1",
      operationType: "DISCONTINUE_PRODUCT",
      resourceScopeId: "discontinue-p1",
      requestKey: "legacy-key-99",
      payloadHash: canonicalHash({ productId: "p1", action: "discontinue", expectedVersion: 4 }),
      canonicalPayload: { productId: "p1", action: "discontinue", expectedVersion: 4 },
      summaryLabel: "Ngừng bán SP1",
      startedAt: "2026-12-14T10:00:00Z",
      status: "UNCERTAIN_LOCKED",
    };
    storage.setItem(
      buildRecoveryStorageKey("t1", "u1", "DISCONTINUE_PRODUCT", "discontinue-p1"),
      JSON.stringify(legacyRecord),
    );
    // Record belonging to another user u2 must never be returned or touched for u1
    storage.setItem(
      buildRecoveryStorageKey("t1", "u2", "CREATE_CATEGORY", "create-category"),
      JSON.stringify({
        ...legacyRecord,
        userId: "u2",
        operationType: "CREATE_CATEGORY",
        resourceScopeId: "create-category",
        requestKey: "other-user-key",
        payloadHash: canonicalHash({ categoryName: "A" }),
        canonicalPayload: { categoryName: "A" },
      }),
    );

    const active = store.listActiveForUser("t1", "u1");
    assert.equal(active.length, 1);
    assert.equal(active[0].ctx.operationType, "CHANGE_PRODUCT_STATUS");
    assert.equal(active[0].ctx.resourceScopeId, "status-p1");
    assert.equal(active[0].state.requestKey, "legacy-key-99");
    assert.equal(active[0].state.status, "UNCERTAIN_LOCKED");
  });

  it("D7-02 & D7-06: corrupted/conflicting legacy recovery locks CORRUPTED_RECOVERY_LOCKED without new keys, and NEEDS_RECONCILIATION stays locked", () => {
    const canonProductCtx = {
      tenantId: "t1",
      userId: "u1",
      operationType: "CHANGE_PRODUCT_STATUS",
      resourceScopeId: "status-p1",
    };
    const canonCatCtx = {
      tenantId: "t1",
      userId: "u1",
      operationType: "UPDATE_CATEGORY",
      resourceScopeId: "cat-c1",
    };

    // 1. Legacy JSON hỏng -> CORRUPTED_RECOVERY_LOCKED, không tự xóa hay cấp key mới
    {
      const s = createMemoryStorage();
      let seq = 0;
      const legacyKey = buildRecoveryStorageKey("t1", "u1", "DISCONTINUE_PRODUCT", "discontinue-p1");
      s.setItem(legacyKey, "{broken-json");
      const st = createInflightRecoveryStore({ storage: s, generateKey: () => `new-${++seq}` });
      const res = st.restoreState(canonProductCtx);
      assert.equal(res.corrupted, true);
      assert.equal(res.state.status, "CORRUPTED_RECOVERY_LOCKED");
      assert.equal(s.getItem(legacyKey), "{broken-json");
      assert.equal(st.startSubmission(canonProductCtx, { a: 1 }, "Ngừng bán").started, false);
      assert.equal(seq, 0);
      assert.equal(st.restoreState(canonProductCtx).state.status, "CORRUPTED_RECOVERY_LOCKED");
      // Cross-tenant / cross-user không bị ảnh hưởng
      assert.equal(st.restoreState({ ...canonProductCtx, tenantId: "t2" }).state.status, "IDLE");
      assert.equal(st.restoreState({ ...canonProductCtx, userId: "u2" }).state.status, "IDLE");
    }

    // 2. Legacy sai schema (giữ salvaged requestKey khi cùng tenant/user)
    {
      const s = createMemoryStorage();
      let seq = 0;
      s.setItem(
        buildRecoveryStorageKey("t1", "u1", "RENAME_CATEGORY", "rename-c1"),
        JSON.stringify({
          schemaVersion: 99,
          tenantId: "t1",
          userId: "u1",
          requestKey: "salvaged-cat-key",
        }),
      );
      const st = createInflightRecoveryStore({ storage: s, generateKey: () => `new-${++seq}` });
      const res = st.restoreState(canonCatCtx);
      assert.equal(res.corrupted, true);
      assert.equal(res.state.status, "CORRUPTED_RECOVERY_LOCKED");
      assert.equal(res.state.requestKey, "salvaged-cat-key");
      assert.equal(st.startSubmission(canonCatCtx, { categoryName: "Mới" }, "Đổi tên").started, false);
      assert.equal(seq, 0);
    }

    // 3. Legacy getItem throws
    {
      const s = createMemoryStorage();
      const targetLegacyKey = buildRecoveryStorageKey("t1", "u1", "ACTIVATE_CATEGORY", "toggle-c1");
      const throwingOnLegacy: StorageLike = {
        getItem: (k) => {
          if (k === targetLegacyKey) throw new Error("Storage read failure");
          return s.getItem(k);
        },
        setItem: (k, v) => s.setItem(k, v),
        removeItem: (k) => s.removeItem(k),
      };
      let seq = 0;
      const st = createInflightRecoveryStore({ storage: throwingOnLegacy, generateKey: () => `new-${++seq}` });
      const res = st.restoreState(canonCatCtx);
      assert.equal(res.corrupted, true);
      assert.equal(res.state.status, "CORRUPTED_RECOVERY_LOCKED");
      assert.equal(st.startSubmission(canonCatCtx, { a: 1 }, "Bật danh mục").started, false);
      assert.equal(seq, 0);
    }

    // 4. Legacy missing payload + 5. Legacy sai hash -> cả hai migrate sang RECOVERY_PAYLOAD_MISSING (vẫn khóa)
    for (const badPayload of [null, { categoryId: "c1", categoryName: "Khác" }]) {
      const s = createMemoryStorage();
      let seq = 0;
      const expectedPayload = { categoryId: "c1", categoryName: "Đúng" };
      s.setItem(
        buildRecoveryStorageKey("t1", "u1", "RENAME_CATEGORY", "rename-c1"),
        JSON.stringify({
          schemaVersion: 1,
          tenantId: "t1",
          userId: "u1",
          operationType: "RENAME_CATEGORY",
          resourceScopeId: "rename-c1",
          requestKey: "legacy-missing-payload-key",
          payloadHash: canonicalHash(expectedPayload),
          canonicalPayload: badPayload,
          summaryLabel: "Đổi tên danh mục",
          startedAt: "2026-12-14T10:00:00Z",
          status: "UNCERTAIN_LOCKED",
        }),
      );
      const st = createInflightRecoveryStore({ storage: s, generateKey: () => `new-${++seq}` });
      const res = st.restoreState(canonCatCtx);
      assert.equal(res.state.status, "RECOVERY_PAYLOAD_MISSING");
      assert.equal(res.state.requestKey, "legacy-missing-payload-key");
      assert.equal(st.startSubmission(canonCatCtx, { categoryName: "Khác" }, "Đổi tên").started, false);
      assert.equal(seq, 0);
    }

    // 7. Canonical + legacy cùng tồn tại -> CORRUPTED_RECOVERY_LOCKED
    {
      const s = createMemoryStorage();
      let seq = 0;
      const p1Payload = { productId: "p1", action: "discontinue", expectedVersion: 1 };
      s.setItem(
        buildRecoveryStorageKey("t1", "u1", "CHANGE_PRODUCT_STATUS", "status-p1"),
        JSON.stringify({
          schemaVersion: 1,
          tenantId: "t1",
          userId: "u1",
          operationType: "CHANGE_PRODUCT_STATUS",
          resourceScopeId: "status-p1",
          requestKey: "canon-k",
          payloadHash: canonicalHash(p1Payload),
          canonicalPayload: p1Payload,
          summaryLabel: "Ngừng bán",
          startedAt: "2026-12-14T10:00:00Z",
          status: "UNCERTAIN_LOCKED",
        }),
      );
      s.setItem(
        buildRecoveryStorageKey("t1", "u1", "REACTIVATE_PRODUCT", "reactivate-p1"),
        JSON.stringify({
          schemaVersion: 1,
          tenantId: "t1",
          userId: "u1",
          operationType: "REACTIVATE_PRODUCT",
          resourceScopeId: "reactivate-p1",
          requestKey: "legacy-k",
          payloadHash: canonicalHash(p1Payload),
          canonicalPayload: p1Payload,
          summaryLabel: "Mở bán",
          startedAt: "2026-12-14T10:05:00Z",
          status: "UNCERTAIN_LOCKED",
        }),
      );
      const st = createInflightRecoveryStore({ storage: s, generateKey: () => `new-${++seq}` });
      assert.equal(st.restoreState(canonProductCtx).state.status, "CORRUPTED_RECOVERY_LOCKED");
      assert.equal(st.startSubmission(canonProductCtx, p1Payload, "Đổi trạng thái").started, false);
      assert.equal(seq, 0);
    }

    // 8. Nhiều legacy record cùng ánh xạ 1 canonical context -> CORRUPTED_RECOVERY_LOCKED
    {
      const s = createMemoryStorage();
      let seq = 0;
      const p = { categoryId: "c1" };
      s.setItem(
        buildRecoveryStorageKey("t1", "u1", "RENAME_CATEGORY", "rename-c1"),
        JSON.stringify({
          schemaVersion: 1,
          tenantId: "t1",
          userId: "u1",
          operationType: "RENAME_CATEGORY",
          resourceScopeId: "rename-c1",
          requestKey: "k-ren",
          payloadHash: canonicalHash(p),
          canonicalPayload: p,
          summaryLabel: "Đổi tên",
          startedAt: "2026-12-14T10:00:00Z",
          status: "UNCERTAIN_LOCKED",
        }),
      );
      s.setItem(
        buildRecoveryStorageKey("t1", "u1", "DEACTIVATE_CATEGORY", "toggle-c1"),
        JSON.stringify({
          schemaVersion: 1,
          tenantId: "t1",
          userId: "u1",
          operationType: "DEACTIVATE_CATEGORY",
          resourceScopeId: "toggle-c1",
          requestKey: "k-deact",
          payloadHash: canonicalHash(p),
          canonicalPayload: p,
          summaryLabel: "Ngừng danh mục",
          startedAt: "2026-12-14T10:01:00Z",
          status: "UNCERTAIN_LOCKED",
        }),
      );
      const st = createInflightRecoveryStore({ storage: s, generateKey: () => `new-${++seq}` });
      assert.equal(st.restoreState(canonCatCtx).state.status, "CORRUPTED_RECOVERY_LOCKED");
      assert.equal(seq, 0);
    }

    // D7-06: NEEDS_RECONCILIATION & FAILED without DEFINITIVE_BUSINESS_REJECTION keep lock
    const locked = onUncertainOrTransientError(
      beginSubmit(createInitialSubmissionState(), () => "k-rec", { a: 1 }, canonicalHash({ a: 1 })),
      "Timeout",
    );
    const afterNeedsRec = onLookupResult(locked, {
      operationType: "STOCK_IN",
      requestKey: "k-rec",
      status: "NEEDS_RECONCILIATION",
      resourceId: null,
      resourceCode: null,
      errorCode: "AMBIGUOUS_OUTCOME",
      rejectionClass: "TRANSIENT_OR_UNCERTAIN",
      errorMessage: "Cần đối chiếu thủ công.",
      updatedAt: "2026-12-14T12:00:00Z",
    });
    assert.equal(afterNeedsRec.status, "UNCERTAIN_LOCKED");
    assert.equal(afterNeedsRec.lastLookupStatus, "NEEDS_RECONCILIATION");

    const afterNonTerminalFailed = onLookupResult(locked, {
      operationType: "STOCK_IN",
      requestKey: "k-rec",
      status: "FAILED",
      resourceId: null,
      resourceCode: null,
      errorCode: "DOWNSTREAM_ERROR",
      rejectionClass: "TRANSIENT_OR_UNCERTAIN",
      errorMessage: "Không chắc thất bại.",
      updatedAt: "2026-12-14T12:01:00Z",
    });
    assert.equal(afterNonTerminalFailed.status, "UNCERTAIN_LOCKED");
  });
});
