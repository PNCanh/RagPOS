import React from "react";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { OriginalReceipt, ReturnsTab } from "@/features/inventory/returns-tab";
import { ReturnReceiveDrawer } from "@/features/inventory/return-receive-drawer";
import { InventoryScreen } from "@/features/inventory/screen";
import { ReturnsScreen } from "@/features/returns/screen";
import { buildRecoveryStorageKey, canonicalHash } from "@/lib/submission-guard";

vi.mock("next/navigation", () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn() }) }));
vi.mock("@/features/session/provider", () => ({
  useSession: () => ({
    user: { userId: "u", tenantId: "t", role: "OWNER" },
    hasPermission: () => true,
    notify: vi.fn(),
  }),
}));

afterEach(()=>{cleanup();vi.unstubAllGlobals();vi.restoreAllMocks();localStorage.clear();sessionStorage.clear();});

it("F11 opens an all-damaged receipt and navigates to its T14 incident", async()=>{
  const count=vi.fn();
  vi.stubGlobal("fetch",vi.fn(async(url:string)=>Response.json(url.includes("/incidents")?
    [{incidentId:"inc1",receiptItemId:"row",productId:"prod",description:"Sai"}]:
    [{receiptId:"receipt1",returnId:"return1",orderId:"order1",
      items:[{receiptItemId:"row",productId:"prod",receivedQuantity:2,sellableQuantity:0,damagedQuantity:2}]}])));
  render(<ReturnsTab history tenantId="t" userId="u" onCount={count}/>);
  expect(await screen.findByText(/Không tăng tồn/)).toBeTruthy();
  fireEvent.click(screen.getByText(/receipt1/));
  fireEvent.click(await screen.findByText(/Mở kiểm kê/));
  expect(count).toHaveBeenCalledWith("inc1","prod");
});

it("successful receipt is not posted again when refresh fails",async()=>{
  let posts=0;
  vi.stubGlobal("fetch",vi.fn(async(_url:string,opts?:RequestInit)=>{
    if(opts?.method==="POST"){
      posts++;
      return Response.json({receiptId:"receipt1",returnId:"return1",status:"CONFIRMED"});
    }
    if(String(_url).includes("/source/")) return Response.json({returnId:"return1",canReceiveStock:true,items:[
      {returnItemId:"row",quantityScale:0,unitCode:"cai",approvedQuantity:3,receivedQuantity:1,remainingAllowed:2,sellableQuantity:1,damagedQuantity:0}]});
    if(posts) throw new Error("offline");
    return Response.json({totalPages:1,items:[{returnId:"return1",orderNumber:"DH01",canReceiveStock:true,status:"PROCESSING",
      stockReturnStatus:"PARTIAL",refundStatus:"PENDING",items:[{returnItemId:"row",sku:"A",productName:"A",
      quantityScale:0,unitCode:"cai",approvedQuantity:3,receivedQuantity:1}]}]});
  }));
  render(<ReturnsTab tenantId="t" userId="u"/>);
  fireEvent.click(await screen.findByText(/Đơn DH01/));
  fireEvent.change(await screen.findByLabelText("Thực nhận"),{target:{value:"2"}});
  fireEvent.click(screen.getByText("Xem lại phiếu"));
  const button=screen.getByText("Xác nhận nhận hàng");
  fireEvent.click(button);
  fireEvent.click(button);
  await waitFor(()=>expect(screen.getByText(/Không tải được dữ liệu/)).toBeTruthy());
  fireEvent.click(screen.getByText("Tải lại"));
  expect(posts).toBe(1);
});

it("warehouse totals override stale Sales quantities even while the callback is pending",async()=>{
  const item={returnItemId:"item",sku:"A",unitCode:"chai",quantityScale:0,approvedQuantity:5,receivedQuantity:0};
  vi.stubGlobal("fetch",vi.fn(async(url:string)=>Response.json(url.includes("/source/") ?
    {returnId:"ret",canReceiveStock:true,syncPending:true,items:[{...item,receivedQuantity:3,damagedQuantity:1,sellableQuantity:2,remainingAllowed:1}]} :
    {totalPages:1,items:[{returnId:"ret",orderNumber:"OLD",status:"PROCESSING",stockReturnStatus:"PARTIAL",refundStatus:"FAILED",canReceiveStock:true,items:[item]}]})));
  render(<ReturnsTab tenantId="t" userId="u"/>);
  fireEvent.click(await screen.findByText(/Đơn OLD/));
  expect(await screen.findByText(/Đang đồng bộ với Sales/)).toBeTruthy();
  expect(screen.getByText(/Còn 1 chai/)).toBeTruthy();
  fireEvent.change(screen.getByLabelText("Thực nhận"),{target:{value:"2"}});
  expect((screen.getByText("Xem lại phiếu") as HTMLButtonElement).disabled).toBe(true);
});

it("finds older receipts by order number and keeps the warehouse history readable when Sales is offline", async()=>{
  const receipt={receiptId:"abc12345-old",returnId:"r1",orderId:"oid",orderNumber:"DH-21",
    items:[{receiptItemId:"row",productId:"prod",receivedQuantity:1,damagedQuantity:1,sellableQuantity:0,damageReasonCode:"EXPIRED"}]};
  vi.stubGlobal("fetch",vi.fn(async(url:string)=>{
    if(url.includes("/source/"))throw new Error("offline");
    if(url.includes("/incidents"))return Response.json([]);
    return Response.json(url.includes("q=DH-21")?[receipt]:[]);
  }));
  render(<ReturnsTab history tenantId="t" userId="u"/>);
  fireEvent.change(screen.getByLabelText("Tìm phiếu trả"),{target:{value:"DH-21"}});
  fireEvent.click(await screen.findByText(/Phiếu abc12345/));
  expect(screen.getAllByText(/Đơn DH-21/).length).toBeGreaterThan(0);
  expect(await screen.findByText(/Hết hạn/)).toBeTruthy();
});

it("D21-01 + D21-07: COUNT_LOCKED and RECEIVED_EXCEEDS_APPROVED stay editable, show inline errors, filter remainingAllowed, and resubmit with a new key", async () => {
  const keys: string[] = [];
  let lookups = 0;
  vi.stubGlobal("fetch", vi.fn(async (url: string, opts?: RequestInit) => {
    if (url.includes("/operations/")) {
      lookups++;
      return Response.json({ status: "NOT_FOUND", requestKey: "k" });
    }
    if (url.includes("/source/")) {
      return Response.json({
        returnId: "ret-1", orderId: "ord-1", orderNumber: "DH-1",
        canReceiveStock: true, syncPending: false, refundStatus: "SUCCEEDED",
        items: [
          { returnItemId: "ri-1", productId: "prod-1", productName: "Sữa tươi", quantityScale: 0, unitCode: "hộp", approvedQuantity: 3, receivedQuantity: 0, remainingAllowed: 3, sellableQuantity: 0, damagedQuantity: 0 },
          { returnItemId: "ri-2", productId: "prod-2", productName: "Bánh quy", quantityScale: 0, unitCode: "gói", approvedQuantity: 2, receivedQuantity: 0, remainingAllowed: 2, sellableQuantity: 0, damagedQuantity: 0 },
        ],
      });
    }
    if (opts?.method === "POST") {
      const hdrs = new Headers(opts.headers);
      keys.push(hdrs.get("Idempotency-Key") ?? "");
      if (keys.length === 1) {
        return new Response(JSON.stringify({
          status: 409,
          errorCode: "COUNT_LOCKED",
          code: "COUNT_LOCKED",
          rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
          message: "Một hoặc nhiều sản phẩm đang được kiểm kê, chưa thể nhận hàng trả.",
          fieldErrors: { "prod-1": "Sản phẩm đang trong phiên kiểm kê, không thể nhập kho." },
        }), { status: 409, headers: { "Content-Type": "application/json" } });
      }
      if (keys.length === 2) {
        return new Response(JSON.stringify({
          status: 409,
          errorCode: "RECEIVED_EXCEEDS_APPROVED",
          code: "RECEIVED_EXCEEDS_APPROVED",
          rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
          message: "Số lượng nhận vượt số lượng được duyệt trả.",
          fieldErrors: { remainingAllowed: "1", "ri-2": "Bánh quy: còn được nhận 1 gói." },
        }), { status: 409, headers: { "Content-Type": "application/json" } });
      }
      return Response.json({ receiptId: "rcpt-ok", returnId: "ret-1", status: "CONFIRMED" }, { status: 201 });
    }
    return Response.json({});
  }));

  const refresh = vi.fn();
  render(<ReturnReceiveDrawer ctx={{ tenantId: "t", userId: "u", refresh }} returnId="ret-1" />);
  const inputs = await screen.findAllByLabelText("Thực nhận");
  fireEvent.change(inputs[0], { target: { value: "1" } });
  fireEvent.change(inputs[1], { target: { value: "2" } });
  fireEvent.click(screen.getByText("Xem lại phiếu"));
  fireEvent.click(screen.getByText("Xác nhận nhận hàng"));

  // 1st failure: COUNT_LOCKED by productId -> inline inside prod-1 fieldset, NOT locked, NO lookup
  const milkFieldset = (await screen.findByText("Sữa tươi")).closest("fieldset")!;
  await waitFor(() => expect(within(milkFieldset).getByText(/đang trong phiên kiểm kê/)).toBeTruthy());
  expect(screen.getAllByText(/đang trong phiên kiểm kê/)).toHaveLength(1);
  expect(lookups).toBe(0);
  expect(screen.queryByText("Thử lại đúng lệnh cũ")).toBeNull();
  expect((screen.getByText("Sửa") as HTMLButtonElement).disabled).toBe(false);

  // Edit: clear locked milk line, keep cookie line=2 -> triggers RECEIVED_EXCEEDS_APPROVED
  fireEvent.click(screen.getByText("Sửa"));
  fireEvent.change(inputs[0], { target: { value: "" } });
  expect((inputs[1] as HTMLInputElement).value).toBe("2");
  fireEvent.click(screen.getByText("Xem lại phiếu"));
  fireEvent.click(screen.getByText("Xác nhận nhận hàng"));

  const cookieFieldset = screen.getByText("Bánh quy").closest("fieldset")!;
  await waitFor(() => expect(within(cookieFieldset).getByText(/còn được nhận 1 gói/)).toBeTruthy());
  expect(lookups).toBe(0);
  // remainingAllowed raw "1" must not appear as an alert
  const alerts = screen.getAllByRole("alert").map((el) => el.textContent?.trim());
  expect(alerts).not.toContain("1");

  // Edit cookie line to 1 and resubmit -> succeeds with a new Idempotency-Key
  fireEvent.click(screen.getByText("Sửa"));
  fireEvent.change(inputs[1], { target: { value: "1" } });
  fireEvent.click(screen.getByText("Xem lại phiếu"));
  fireEvent.click(screen.getByText("Xác nhận nhận hàng"));

  await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1));
  expect(keys).toHaveLength(3);
  expect(new Set(keys).size).toBe(3);
});

it("D21-01: IDEMPOTENCY_KEY_REUSED enters CONFLICT_LOCKED", async () => {
  let lookups = 0;
  vi.stubGlobal("fetch", vi.fn(async (url: string, opts?: RequestInit) => {
    if (url.includes("/operations/")) {
      lookups++;
      return Response.json({ status: "NOT_FOUND", requestKey: "k" });
    }
    if (url.includes("/source/")) {
      return Response.json({
        returnId: "ret-c", orderId: "ord-c", orderNumber: "DH-C",
        canReceiveStock: true, syncPending: false, refundStatus: "SUCCEEDED",
        items: [{ returnItemId: "ri-c", productId: "prod-c", productName: "Trà", quantityScale: 0, unitCode: "chai", approvedQuantity: 2, receivedQuantity: 0, remainingAllowed: 2, sellableQuantity: 0, damagedQuantity: 0 }],
      });
    }
    if (opts?.method === "POST") {
      return new Response(JSON.stringify({
        status: 409,
        errorCode: "IDEMPOTENCY_KEY_REUSED",
        code: "IDEMPOTENCY_KEY_REUSED",
        rejectionClass: "IDEMPOTENCY_CONFLICT",
        message: "Mã yêu cầu đã được dùng cho nội dung khác.",
      }), { status: 409, headers: { "Content-Type": "application/json" } });
    }
    return Response.json({});
  }));

  render(<ReturnReceiveDrawer ctx={{ tenantId: "t", userId: "u", refresh: vi.fn() }} returnId="ret-c" />);
  fireEvent.change(await screen.findByLabelText("Thực nhận"), { target: { value: "1" } });
  fireEvent.click(screen.getByText("Xem lại phiếu"));
  fireEvent.click(screen.getByText("Xác nhận nhận hàng"));

  await waitFor(() => expect(lookups).toBe(1));
  expect((screen.getByText("Sửa") as HTMLButtonElement).disabled).toBe(true);
  expect(screen.getByText("Tra trạng thái")).toBeTruthy();
  expect(screen.queryByText("Thử lại đúng lệnh cũ")).toBeNull();
});

it("D21-02: clears sourceIncidentId after opening incident count so subsequent normal count sends sourceIncidentId null", async () => {
  const openBodies: Array<Record<string, unknown>> = [];
  let activeSession: Record<string, unknown> | null = null;
  vi.stubGlobal("fetch", vi.fn(async (url: string, opts?: RequestInit) => {
    if (url.includes("/api/auth/me")) {
      return Response.json({
        userId: "u1", tenantId: "t1", role: "WAREHOUSE_STAFF", fullName: "Kho",
        permissions: ["product.read", "inventory.read", "inventory.count", "inventory.return.receive", "inventory.history.read"],
      });
    }
    if (url.includes("/api/inventory/counts/sessions/active")) {
      return Response.json({ activeSession });
    }
    if (url.includes("/api/products?")) {
      return Response.json({
        page: 0, size: 50, totalElements: 2, totalPages: 1,
        items: [
          { productId: "prod-1", tenantId: "t1", sku: "SP1", productName: "Sản phẩm 1", unitCode: "chai", quantityScale: 0, sellingPrice: 10000, status: "ACTIVE", version: 1, initialStockIntentType: "ZERO_BALANCE_INIT", initialStockStatus: "SUCCEEDED", initialQuantity: 0 },
          { productId: "prod-2", tenantId: "t1", sku: "SP2", productName: "Sản phẩm 2", unitCode: "chai", quantityScale: 0, sellingPrice: 10000, status: "ACTIVE", version: 1, initialStockIntentType: "ZERO_BALANCE_INIT", initialStockStatus: "SUCCEEDED", initialQuantity: 0 },
        ],
      });
    }
    if (url.includes("/api/products/prod-")) {
      const pid = url.endsWith("prod-1") ? "prod-1" : "prod-2";
      return Response.json({
        product: { productId: pid, tenantId: "t1", sku: pid === "prod-1" ? "SP1" : "SP2", productName: pid, unitCode: "chai", quantityScale: 0, sellingPrice: 10000, status: "ACTIVE", version: 1, initialStockIntentType: "ZERO_BALANCE_INIT", initialStockStatus: "SUCCEEDED", initialQuantity: 0 },
        recentChanges: [],
      });
    }
    if (url.includes("/api/inventory/counts/sessions") && opts?.method === "POST" && !url.includes("/cancel")) {
      const parsed = JSON.parse(String(opts.body));
      openBodies.push(parsed);
      activeSession = {
        sessionId: "sess-" + openBodies.length,
        productId: parsed.productId,
        status: "OPEN",
        openedAt: new Date().toISOString(),
        expiresAt: new Date(Date.now() + 600_000).toISOString(),
        extensionCount: 0,
        maxExtensions: 2,
        recountOfAdjustmentId: null,
        recountOfCountId: null,
        sourceIncidentId: parsed.sourceIncidentId ?? null,
        resumedExisting: false,
      };
      return Response.json(activeSession, { status: 201 });
    }
    if (url.includes("/cancel") && opts?.method === "POST") {
      const cancelled = { ...activeSession, status: "CANCELLED" };
      activeSession = null;
      return Response.json(cancelled);
    }
    return Response.json({ items: [] });
  }));

  render(<InventoryScreen initialSourceIncidentId="inc-1" />);
  const openBtns = await screen.findAllByText("Mở phiên kiểm kê");
  fireEvent.click(openBtns[0]);
  await screen.findByText(/Phiên kiểm kê mù:/);
  expect(openBodies).toHaveLength(1);
  expect(openBodies[0].sourceIncidentId).toBe("inc-1");

  // Cancel first session
  fireEvent.click(screen.getByText("Hủy phiên"));
  const confirmCancel = await screen.findByText("Xác nhận hủy");
  fireEvent.click(confirmCancel);

  // Open a normal count for prod-2 -> sourceIncidentId must be null
  const sp2Row = (await screen.findByText("SP2")).closest("tr")!;
  fireEvent.click(within(sp2Row).getByRole("button"));
  await screen.findByText(/Phiên kiểm kê mù:/);
  expect(openBodies).toHaveLength(2);
  expect(openBodies[1].productId).toBe("prod-2");
  expect(openBodies[1].sourceIncidentId).toBeNull();
});

it("D20-08: timeout -> reload -> NOT_FOUND/PROCESSING stays locked with same requestKey, and late commit resolves on lookup or retry", async () => {
  const postedKeys: string[] = [];
  const postedBodies: string[] = [];
  let lookupPhase = 0;
  let postAttempt = 0;

  vi.stubGlobal("fetch", vi.fn(async (url: string, opts?: RequestInit) => {
    if (url.includes("/operations/")) {
      lookupPhase++;
      if (lookupPhase === 1 || lookupPhase === 2) {
        return Response.json({ operationType: "CONFIRM_RETURN_RECEIPT", requestKey: postedKeys[0], status: "NOT_FOUND" });
      }
      if (lookupPhase === 3) {
        return Response.json({ operationType: "CONFIRM_RETURN_RECEIPT", requestKey: postedKeys[0], status: "PROCESSING" });
      }
      return Response.json({ operationType: "CONFIRM_RETURN_RECEIPT", requestKey: postedKeys[0], status: "SUCCEEDED", resourceId: "rcpt-late" });
    }
    if (url.includes("/source/")) {
      return Response.json({
        returnId: "ret-t1", orderId: "ord-t1", orderNumber: "DH-T1",
        canReceiveStock: true, syncPending: false, refundStatus: "SUCCEEDED",
        items: [{ returnItemId: "ri-t1", productId: "prod-t1", productName: "Trà xanh", quantityScale: 0, unitCode: "chai", approvedQuantity: 3, receivedQuantity: 0, remainingAllowed: 3, sellableQuantity: 0, damagedQuantity: 0 }],
      });
    }
    if (opts?.method === "POST") {
      postAttempt++;
      postedKeys.push(new Headers(opts.headers).get("Idempotency-Key") ?? "");
      postedBodies.push(String(opts.body ?? ""));
      if (postAttempt === 1) {
        throw new Error("Network timeout");
      }
      return Response.json({ receiptId: "rcpt-late", returnId: "ret-t1", status: "CONFIRMED" }, { status: 201 });
    }
    return Response.json({});
  }));

  const storageKey = buildRecoveryStorageKey("t", "u", "CONFIRM_RETURN_RECEIPT", "ret-t1");
  const refresh = vi.fn();
  const { unmount } = render(<ReturnReceiveDrawer ctx={{ tenantId: "t", userId: "u", refresh }} returnId="ret-t1" />);
  fireEvent.change(await screen.findByLabelText("Thực nhận"), { target: { value: "2" } });
  fireEvent.click(screen.getByText("Xem lại phiếu"));
  fireEvent.click(screen.getByText("Xác nhận nhận hàng"));

  await screen.findByText("Thử lại đúng lệnh cũ");
  expect(postedKeys).toHaveLength(1);
  const originalKey = postedKeys[0];
  expect(originalKey).toBeTruthy();
  expect(sessionStorage.getItem(storageKey)).toContain(originalKey);

  // Simulate page reload
  unmount();
  render(<ReturnReceiveDrawer ctx={{ tenantId: "t", userId: "u", refresh }} returnId="ret-t1" />);

  // Auto-lookup returned NOT_FOUND -> MUST stay locked, keep record, no unlock button
  await screen.findByText(/Chưa ghi nhận thao tác hoàn tất/);
  expect((screen.getByLabelText("Thực nhận") as HTMLInputElement).disabled).toBe(true);
  expect(screen.queryByText(/Mở khóa/)).toBeNull();
  expect(sessionStorage.getItem(storageKey)).toContain(originalKey);

  // Manual check returns PROCESSING -> MUST still stay locked with same key
  fireEvent.click(screen.getByText("Tra trạng thái"));
  await screen.findByText(/vẫn đang xử lý/);
  expect((screen.getByLabelText("Thực nhận") as HTMLInputElement).disabled).toBe(true);
  expect(sessionStorage.getItem(storageKey)).toContain(originalKey);

  // Retry exact old command -> sends EXACT same requestKey and canonicalPayload (no duplicate)
  fireEvent.click(screen.getByText("Thử lại đúng lệnh cũ"));
  await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1));
  expect(postedKeys).toHaveLength(2);
  expect(postedKeys[1]).toBe(originalKey);
  expect(postedBodies[1]).toBe(postedBodies[0]);
  expect(sessionStorage.getItem(storageKey)).toBeNull();
});

it("D20-08: RECOVERY_PAYLOAD_MISSING verifies exact hash without guessing expectedReceivedQuantity and never unlocks on NOT_FOUND", async () => {
  // Case 1: remainingAllowed dropped to 0 (e.g. shared SALE_OUT) while receivedQuantity is still 0 -> wrong hash rejected, exact hash recovers to UNCERTAIN_LOCKED
  const originalBody = {
    returnId: "ret-m",
    lines: [{ returnItemId: "ri-m", expectedReceivedQuantity: 0, receivedQuantity: 2, damagedQuantity: 0, damageReasonCode: null, damageReasonDetail: null }],
  };
  const storageKey = buildRecoveryStorageKey("t", "u", "CONFIRM_RETURN_RECEIPT", "ret-m");
  sessionStorage.setItem(storageKey, JSON.stringify({
    schemaVersion: 1, tenantId: "t", userId: "u", operationType: "CONFIRM_RETURN_RECEIPT",
    resourceScopeId: "ret-m", requestKey: "req-missing-1", payloadHash: canonicalHash(originalBody),
    canonicalPayload: null, summaryLabel: "Nhận trả DH-M", startedAt: new Date().toISOString(), status: "RECOVERY_PAYLOAD_MISSING",
  }));

  const retriedKeys: string[] = [];
  vi.stubGlobal("fetch", vi.fn(async (url: string, opts?: RequestInit) => {
    if (url.includes("/operations/")) {
      return Response.json({ operationType: "CONFIRM_RETURN_RECEIPT", requestKey: "req-missing-1", status: "NOT_FOUND" });
    }
    if (url.includes("/source/")) {
      return Response.json({
        returnId: "ret-m", orderId: "ord-m", orderNumber: "DH-M",
        canReceiveStock: false, syncPending: false, refundStatus: "SUCCEEDED",
        items: [{ returnItemId: "ri-m", productId: "prod-m", productName: "Nước suối", quantityScale: 0, unitCode: "chai", approvedQuantity: 2, receivedQuantity: 0, remainingAllowed: 0, sellableQuantity: 0, damagedQuantity: 0 }],
      });
    }
    if (opts?.method === "POST") {
      retriedKeys.push(new Headers(opts.headers).get("Idempotency-Key") ?? "");
      return Response.json({ receiptId: "rcpt-m", returnId: "ret-m", status: "CONFIRMED" }, { status: 201 });
    }
    return Response.json({});
  }));

  const refresh1 = vi.fn();
  render(<ReturnReceiveDrawer ctx={{ tenantId: "t", userId: "u", refresh: refresh1 }} returnId="ret-m" />);
  const input = await screen.findByLabelText("Thực nhận");
  expect(screen.queryByText(/Mở khóa/)).toBeNull();

  // Wrong input -> hash mismatch, stays RECOVERY_PAYLOAD_MISSING, no retry button
  fireEvent.change(input, { target: { value: "1" } });
  fireEvent.click(screen.getByText("Đối chiếu nội dung gốc"));
  expect(await screen.findByText(/sai hash/i)).toBeTruthy();
  expect(screen.queryByText("Thử lại đúng lệnh cũ")).toBeNull();
  expect(sessionStorage.getItem(storageKey)).toContain("req-missing-1");

  // Exact input -> hash matches -> transitions to UNCERTAIN_LOCKED and retries with exact original key
  fireEvent.change(input, { target: { value: "2" } });
  fireEvent.click(screen.getByText("Đối chiếu nội dung gốc"));
  const retryBtn = await screen.findByText("Thử lại đúng lệnh cũ");
  fireEvent.click(retryBtn);
  await waitFor(() => expect(refresh1).toHaveBeenCalledTimes(1));
  expect(retriedKeys).toEqual(["req-missing-1"]);
  expect(sessionStorage.getItem(storageKey)).toBeNull();

  // Case 2: receivedQuantity / expectedReceivedQuantity changed on server (0 -> 1) + lookup NOT_FOUND ->
  // MUST NOT guess expectedReceivedQuantity=0 and MUST NOT unlock on NOT_FOUND; late commit still resolves via Tra trạng thái
  cleanup();
  let lateLookupCount = 0;
  const changedBody = {
    returnId: "ret-m2",
    lines: [{ returnItemId: "ri-m2", expectedReceivedQuantity: 0, receivedQuantity: 1, damagedQuantity: 0, damageReasonCode: null, damageReasonDetail: null }],
  };
  const storageKey2 = buildRecoveryStorageKey("t", "u", "CONFIRM_RETURN_RECEIPT", "ret-m2");
  sessionStorage.setItem(storageKey2, JSON.stringify({
    schemaVersion: 1, tenantId: "t", userId: "u", operationType: "CONFIRM_RETURN_RECEIPT",
    resourceScopeId: "ret-m2", requestKey: "req-missing-2", payloadHash: canonicalHash(changedBody),
    canonicalPayload: null, summaryLabel: "Nhận trả DH-M2", startedAt: new Date().toISOString(), status: "RECOVERY_PAYLOAD_MISSING",
  }));
  vi.stubGlobal("fetch", vi.fn(async (url: string) => {
    if (url.includes("/operations/")) {
      lateLookupCount++;
      if (lateLookupCount === 1) {
        return Response.json({ operationType: "CONFIRM_RETURN_RECEIPT", requestKey: "req-missing-2", status: "NOT_FOUND" });
      }
      return Response.json({ operationType: "CONFIRM_RETURN_RECEIPT", requestKey: "req-missing-2", status: "SUCCEEDED", resourceId: "rcpt-late-2" });
    }
    if (url.includes("/source/")) {
      return Response.json({
        returnId: "ret-m2", orderId: "ord-m2", orderNumber: "DH-M2",
        canReceiveStock: true, syncPending: false, refundStatus: "SUCCEEDED",
        items: [{ returnItemId: "ri-m2", productId: "prod-m2", productName: "Nước ngọt", quantityScale: 0, unitCode: "chai", approvedQuantity: 2, receivedQuantity: 1, remainingAllowed: 1, sellableQuantity: 1, damagedQuantity: 0 }],
      });
    }
    return Response.json({});
  }));
  const refresh2 = vi.fn();
  render(<ReturnReceiveDrawer ctx={{ tenantId: "t", userId: "u", refresh: refresh2 }} returnId="ret-m2" />);
  const input2 = await screen.findByLabelText("Thực nhận");
  await waitFor(() => expect(lateLookupCount).toBe(1));
  expect(screen.queryByText(/Mở khóa/)).toBeNull();

  // Re-entering qty=1 uses current receivedQuantity=1 (does NOT guess 0) -> hash mismatch, stays locked safely
  fireEvent.change(input2, { target: { value: "1" } });
  fireEvent.click(screen.getByText("Đối chiếu nội dung gốc"));
  expect(await screen.findByText(/sai hash/i)).toBeTruthy();
  expect(screen.queryByText("Thử lại đúng lệnh cũ")).toBeNull();
  expect(sessionStorage.getItem(storageKey2)).toContain("req-missing-2");

  // Delayed original request commits late -> Tra trạng thái resolves to SUCCEEDED, clears lock & refreshes
  fireEvent.click(screen.getByText("Tra trạng thái"));
  await waitFor(() => expect(refresh2).toHaveBeenCalledTimes(1));
  expect(sessionStorage.getItem(storageKey2)).toBeNull();
});

it("D20-08: lookup FAILED (definitive) unlocks and rotates key, non-definitive FAILED stays locked, and both Sales & Inventory PendingReceipts recover", async () => {
  // 1) Lookup FAILED with DEFINITIVE_BUSINESS_REJECTION unlocks & rotates key; without rejectionClass stays locked
  const storageKey = buildRecoveryStorageKey("t", "u", "CONFIRM_RETURN_RECEIPT", "ret-f");
  const body = {
    returnId: "ret-f",
    lines: [{ returnItemId: "ri-f", expectedReceivedQuantity: 0, receivedQuantity: 1, damagedQuantity: 0, damageReasonCode: null, damageReasonDetail: null }],
  };
  sessionStorage.setItem(storageKey, JSON.stringify({
    schemaVersion: 1, tenantId: "t", userId: "u", operationType: "CONFIRM_RETURN_RECEIPT",
    resourceScopeId: "ret-f", requestKey: "req-failed-old", payloadHash: canonicalHash(body),
    canonicalPayload: body, summaryLabel: "Nhận trả DH-F", startedAt: new Date().toISOString(), status: "UNCERTAIN_LOCKED",
  }));

  let lookupCall = 0;
  const submittedKeys: string[] = [];
  vi.stubGlobal("fetch", vi.fn(async (url: string, opts?: RequestInit) => {
    if (url.includes("/operations/")) {
      lookupCall++;
      if (lookupCall === 1) {
        return Response.json({ operationType: "CONFIRM_RETURN_RECEIPT", requestKey: "req-failed-old", status: "FAILED", errorCode: "UNKNOWN", errorMessage: "Chưa rõ lỗi" });
      }
      return Response.json({
        operationType: "CONFIRM_RETURN_RECEIPT", requestKey: "req-failed-old", status: "FAILED",
        rejectionClass: "DEFINITIVE_BUSINESS_REJECTION", errorCode: "RETURN_NOT_RECEIVABLE", errorMessage: "Yêu cầu chưa đủ điều kiện.",
      });
    }
    if (url.includes("/source/")) {
      return Response.json({
        returnId: "ret-f", orderId: "ord-f", orderNumber: "DH-F",
        canReceiveStock: true, syncPending: false, refundStatus: "SUCCEEDED",
        items: [{ returnItemId: "ri-f", productId: "prod-f", productName: "Bánh mì", quantityScale: 0, unitCode: "cái", approvedQuantity: 2, receivedQuantity: 0, remainingAllowed: 2, sellableQuantity: 0, damagedQuantity: 0 }],
      });
    }
    if (opts?.method === "POST") {
      submittedKeys.push(new Headers(opts.headers).get("Idempotency-Key") ?? "");
      return Response.json({ receiptId: "rcpt-new", returnId: "ret-f", status: "CONFIRMED" }, { status: 201 });
    }
    return Response.json({});
  }));

  const refresh = vi.fn();
  render(<ReturnReceiveDrawer ctx={{ tenantId: "t", userId: "u", refresh }} returnId="ret-f" />);
  await waitFor(() => expect(lookupCall).toBe(1));
  // Non-definitive FAILED stays locked
  expect((await screen.findByLabelText("Thực nhận") as HTMLInputElement).disabled).toBe(true);
  expect(sessionStorage.getItem(storageKey)).toContain("req-failed-old");

  // Definitive FAILED unlocks, clears storage, rotates to new key
  fireEvent.click(screen.getByText("Tra trạng thái"));
  await waitFor(() => expect((screen.getByLabelText("Thực nhận") as HTMLInputElement).disabled).toBe(false));
  expect(sessionStorage.getItem(storageKey)).toBeNull();
  fireEvent.change(screen.getByLabelText("Thực nhận"), { target: { value: "1" } });
  fireEvent.click(screen.getByText("Xem lại phiếu"));
  fireEvent.click(screen.getByText("Xác nhận nhận hàng"));
  await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1));
  expect(submittedKeys).toHaveLength(1);
  expect(submittedKeys[0]).not.toBe("req-failed-old");

  // 2) Both Sales (ReturnsScreen) and Inventory (ReturnsTab) surface PendingReceipts and recover SUCCEEDED
  for (const entryPoint of ["sales", "inventory"] as const) {
    cleanup();
    sessionStorage.clear();
    const recKey = buildRecoveryStorageKey("t", "u", "CONFIRM_RETURN_RECEIPT", "ret-shared-1234");
    const sharedBody = {
      returnId: "ret-shared-1234",
      lines: [{ returnItemId: "ri-s", expectedReceivedQuantity: 0, receivedQuantity: 1, damagedQuantity: 0, damageReasonCode: null, damageReasonDetail: null }],
    };
    sessionStorage.setItem(recKey, JSON.stringify({
      schemaVersion: 1, tenantId: "t", userId: "u", operationType: "CONFIRM_RETURN_RECEIPT",
      resourceScopeId: "ret-shared-1234", requestKey: "req-shared-" + entryPoint, payloadHash: canonicalHash(sharedBody),
      canonicalPayload: sharedBody, summaryLabel: "Nhận trả DH-S", startedAt: new Date().toISOString(), status: "UNCERTAIN_LOCKED",
    }));
    let listCalls = 0;
    vi.stubGlobal("fetch", vi.fn(async (url: string) => {
      if (url.includes("/operations/")) {
        return Response.json({ operationType: "CONFIRM_RETURN_RECEIPT", requestKey: "req-shared-" + entryPoint, status: "SUCCEEDED", resourceId: "rcpt-s" });
      }
      if (url.includes("/source/")) {
        return Response.json({
          returnId: "ret-shared-1234", orderId: "ord-s", orderNumber: "DH-S",
          canReceiveStock: false, syncPending: false, refundStatus: "SUCCEEDED",
          items: [{ returnItemId: "ri-s", productId: "prod-s", productName: "Sữa", quantityScale: 0, unitCode: "hộp", approvedQuantity: 1, receivedQuantity: 1, remainingAllowed: 0, sellableQuantity: 1, damagedQuantity: 0 }],
        });
      }
      if (url.startsWith("/api/returns")) {
        listCalls++;
        return Response.json({ totalPages: 1, totalElements: 0, page: 0, items: [] });
      }
      return Response.json({});
    }));

    render(entryPoint === "sales" ? <ReturnsScreen /> : <ReturnsTab tenantId="t" userId="u" />);
    const pendingBtn = await screen.findByText(/Kiểm tra phiếu đang gửi · ret-shar/);
    fireEvent.click(pendingBtn);
    await waitFor(() => expect(sessionStorage.getItem(recKey)).toBeNull());
    await waitFor(() => expect(listCalls).toBeGreaterThanOrEqual(2));
  }
});

it("D21-06: only prompts window.confirm when ReturnReceiveDrawer has non-empty unsaved input", async () => {
  const confirmSpy = vi.spyOn(window, "confirm").mockReturnValue(true);
  vi.stubGlobal("fetch", vi.fn(async (url: string) => {
    if (url.includes("/source/")) {
      return Response.json({
        returnId: "ret-d", orderId: "ord-d", orderNumber: "DH-D",
        canReceiveStock: true, syncPending: false, refundStatus: "SUCCEEDED",
        items: [{ returnItemId: "ri-d", productId: "prod-d", productName: "Cà phê", quantityScale: 0, unitCode: "gói", approvedQuantity: 2, receivedQuantity: 0, remainingAllowed: 2, sellableQuantity: 0, damagedQuantity: 0 }],
      });
    }
    return Response.json({
      totalPages: 1, totalElements: 1, page: 0,
      items: [{
        returnId: "ret-d", orderId: "ord-d", orderNumber: "DH-D", reason: "Lỗi",
        refundAmount: 10000, status: "APPROVED", refundStatus: "SUCCEEDED", stockReturnStatus: "PENDING",
        canReceiveStock: true, createdAt: "2026-12-20T00:00:00Z", decidedAt: "2026-12-20T00:00:00Z",
        items: [{ returnItemId: "ri-d", orderItemId: "oi-d", productId: "prod-d", sku: "CF1", productName: "Cà phê", quantityScale: 0, unitCode: "gói", soldQuantity: 2, requestedQuantity: 2, approvedQuantity: 2, approvedRefundAmount: 10000, receivedQuantity: 0 }],
      }],
    });
  }));

  // 1) ReturnsTab: open empty & close -> no confirm
  render(<ReturnsTab tenantId="t" userId="u" />);
  const rowBtn = await screen.findByText(/Đơn DH-D/);
  fireEvent.click(rowBtn);
  await screen.findByLabelText("Thực nhận");
  fireEvent.click(rowBtn);
  expect(confirmSpy).not.toHaveBeenCalled();

  // Type then clear -> still no confirm
  fireEvent.click(rowBtn);
  const input = await screen.findByLabelText("Thực nhận");
  fireEvent.change(input, { target: { value: "1" } });
  fireEvent.change(input, { target: { value: "" } });
  fireEvent.click(rowBtn);
  expect(confirmSpy).not.toHaveBeenCalled();

  // Type non-empty & close -> confirm IS called
  fireEvent.click(rowBtn);
  fireEvent.change(await screen.findByLabelText("Thực nhận"), { target: { value: "1" } });
  fireEvent.click(rowBtn);
  expect(confirmSpy).toHaveBeenCalledTimes(1);

  // 2) ReturnsScreen modal: open empty & close -> no confirm; type & close -> confirm
  cleanup();
  confirmSpy.mockClear();
  render(<ReturnsScreen />);
  fireEvent.click(await screen.findByText("Nhận hàng trả"));
  await screen.findByLabelText("Thực nhận");
  fireEvent.click(screen.getByLabelText("Đóng"));
  expect(confirmSpy).not.toHaveBeenCalled();

  fireEvent.click(screen.getByText("Nhận hàng trả"));
  fireEvent.change(await screen.findByLabelText("Thực nhận"), { target: { value: "1" } });
  fireEvent.click(screen.getByLabelText("Đóng"));
  expect(confirmSpy).toHaveBeenCalledTimes(1);
});

it("D21-09: ReturnsScreen ReturnDetailModal renders T14 incidents, OriginalReceipt loads receipt, and CountResult handles authorized & unauthorized", async () => {
  let allowCount = true;
  vi.stubGlobal("fetch", vi.fn(async (url: string) => {
    if (url.startsWith("/api/returns")) {
      return Response.json({
        totalPages: 1, totalElements: 1, page: 0,
        items: [{
          returnId: "ret-inc", orderId: "ord-inc", orderNumber: "DH-INC", reason: "Lỗi",
          refundAmount: 20000, status: "COMPLETED", refundStatus: "SUCCEEDED", stockReturnStatus: "RECEIVED",
          canReceiveStock: false, createdAt: "2026-12-20T00:00:00Z", decidedAt: "2026-12-20T00:00:00Z",
          incidents: [{ incidentId: "inc-999", receiptId: "rcpt-88881111", description: "Thiếu 1 hộp khi kiểm lại", reportedAt: "2026-12-20T01:00:00Z" }],
          items: [{ returnItemId: "ri-inc", orderItemId: "oi-inc", productId: "prod-inc", sku: "SP1", productName: "Sữa", quantityScale: 0, unitCode: "hộp", soldQuantity: 2, requestedQuantity: 2, approvedQuantity: 2, approvedRefundAmount: 20000, receivedQuantity: 2 }],
        }],
      });
    }
    if (url.includes("/incidents/inc-999/link")) {
      return Response.json(allowCount
        ? { receiptId: "rcpt-88881111", countId: "cnt-12345678", deltaQuantity: -1, adjustmentId: "adj-87654321", adjustmentStatus: "APPROVED" }
        : { receiptId: "rcpt-88881111", countId: null, deltaQuantity: null, adjustmentId: null, adjustmentStatus: null });
    }
    if (url.includes("/api/inventory/return-receipts/rcpt-88881111/incidents")) {
      return Response.json([{ incidentId: "inc-999", receiptItemId: "row-1", productId: "prod-inc", linkedCountId: "cnt-12345678", description: "Thiếu 1 hộp khi kiểm lại" }]);
    }
    if (url.includes("/api/inventory/return-receipts/rcpt-88881111")) {
      return Response.json({
        receiptId: "rcpt-88881111", returnId: "ret-inc", orderId: "ord-inc", status: "CONFIRMED",
        items: [{ receiptItemId: "row-1", returnItemId: "ri-inc", productId: "prod-inc", receivedQuantity: 2, damagedQuantity: 0, sellableQuantity: 2 }],
      });
    }
    if (url.includes("/api/inventory/return-receipts/page")) {
      return Response.json([{
        receiptId: "rcpt-88881111", returnId: "ret-inc", orderId: "ord-inc", orderNumber: "DH-INC", status: "CONFIRMED",
        items: [{ receiptItemId: "row-1", returnItemId: "ri-inc", productId: "prod-inc", receivedQuantity: 2, damagedQuantity: 0, sellableQuantity: 2 }],
      }]);
    }
    if (url.includes("/source/")) {
      return Response.json({
        returnId: "ret-inc", orderId: "ord-inc", orderNumber: "DH-INC", canReceiveStock: false, syncPending: false, refundStatus: "SUCCEEDED",
        items: [{ returnItemId: "ri-inc", productId: "prod-inc", productName: "Sữa", quantityScale: 0, unitCode: "hộp", approvedQuantity: 2, receivedQuantity: 2, remainingAllowed: 0, sellableQuantity: 2, damagedQuantity: 0 }],
      });
    }
    return Response.json({});
  }));

  // 1) ReturnDetailModal shows T14 incident warning
  render(<ReturnsScreen />);
  fireEvent.click(await screen.findByText("Chi tiết"));
  expect(await screen.findByText(/Kho báo sai sót · Phiếu rcpt-888 · Thiếu 1 hộp khi kiểm lại/)).toBeTruthy();

  // 2) OriginalReceipt loads and displays original receipt
  cleanup();
  render(<OriginalReceipt id="inc-999" />);
  fireEvent.click(screen.getByText("Xem phiếu nhận trả gốc"));
  expect(await screen.findByText(/Phiếu rcpt-888/)).toBeTruthy();
  expect(screen.getByText(/Thiếu 1 hộp khi kiểm lại/)).toBeTruthy();

  // 3) CountResult shows count + adjustment when authorized, and permission message when countId is null
  cleanup();
  render(<ReturnsTab history tenantId="t" userId="u" />);
  fireEvent.click(await screen.findByText(/Phiếu rcpt-888/));
  const resultBtn = await screen.findByText("Xem kết quả kiểm kê");
  fireEvent.click(resultBtn);
  expect(await screen.findByText(/Phiếu đếm cnt-1234 · Chênh lệch -1 · Điều chỉnh adj-8765 · APPROVED/)).toBeTruthy();

  allowCount = false;
  fireEvent.click(resultBtn);
  expect(await screen.findByText("Bạn không có quyền xem chi tiết kết quả này.")).toBeTruthy();
});
