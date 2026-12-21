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

it("D21-04: RECOVERY_PAYLOAD_MISSING allows hash verification when remainingAllowed dropped to 0 and allows safe unlock on NOT_FOUND", async () => {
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

  vi.stubGlobal("fetch", vi.fn(async (url: string) => {
    if (url.includes("/operations/")) {
      return Response.json({ operationType: "CONFIRM_RETURN_RECEIPT", requestKey: "req-missing-1", status: "NOT_FOUND" });
    }
    if (url.includes("/source/")) {
      return Response.json({
        returnId: "ret-m", orderId: "ord-m", orderNumber: "DH-M",
        canReceiveStock: false, syncPending: false, refundStatus: "SUCCEEDED",
        items: [{ returnItemId: "ri-m", productId: "prod-m", productName: "Nước suối", quantityScale: 0, unitCode: "chai", approvedQuantity: 2, receivedQuantity: 2, remainingAllowed: 0, sellableQuantity: 2, damagedQuantity: 0 }],
      });
    }
    return Response.json({});
  }));

  render(<ReturnReceiveDrawer ctx={{ tenantId: "t", userId: "u", refresh: vi.fn() }} returnId="ret-m" />);
  const input = await screen.findByLabelText("Thực nhận");
  fireEvent.change(input, { target: { value: "2" } });
  const reviewBtn = screen.getByText("Xem lại phiếu") as HTMLButtonElement;
  expect(reviewBtn.disabled).toBe(false);
  fireEvent.click(reviewBtn);
  fireEvent.click(screen.getByText("Xác nhận nhận hàng"));
  expect(await screen.findByText("Thử lại đúng lệnh cũ")).toBeTruthy();

  // Case 2: unrecoverable hash (original expectedReceivedQuantity was 1, now 2) + lookup NOT_FOUND -> safe unlock
  cleanup();
  const changedBody = {
    returnId: "ret-m2",
    lines: [{ returnItemId: "ri-m2", expectedReceivedQuantity: 1, receivedQuantity: 1, damagedQuantity: 0, damageReasonCode: null, damageReasonDetail: null }],
  };
  const storageKey2 = buildRecoveryStorageKey("t", "u", "CONFIRM_RETURN_RECEIPT", "ret-m2");
  sessionStorage.setItem(storageKey2, JSON.stringify({
    schemaVersion: 1, tenantId: "t", userId: "u", operationType: "CONFIRM_RETURN_RECEIPT",
    resourceScopeId: "ret-m2", requestKey: "req-missing-2", payloadHash: canonicalHash(changedBody),
    canonicalPayload: null, summaryLabel: "Nhận trả DH-M2", startedAt: new Date().toISOString(), status: "RECOVERY_PAYLOAD_MISSING",
  }));
  vi.stubGlobal("fetch", vi.fn(async (url: string) => {
    if (url.includes("/operations/")) {
      return Response.json({ operationType: "CONFIRM_RETURN_RECEIPT", requestKey: "req-missing-2", status: "NOT_FOUND" });
    }
    if (url.includes("/source/")) {
      return Response.json({
        returnId: "ret-m2", orderId: "ord-m2", orderNumber: "DH-M2",
        canReceiveStock: false, syncPending: false, refundStatus: "SUCCEEDED",
        items: [{ returnItemId: "ri-m2", productId: "prod-m2", productName: "Nước ngọt", quantityScale: 0, unitCode: "chai", approvedQuantity: 2, receivedQuantity: 2, remainingAllowed: 0, sellableQuantity: 2, damagedQuantity: 0 }],
      });
    }
    return Response.json({});
  }));
  render(<ReturnReceiveDrawer ctx={{ tenantId: "t", userId: "u", refresh: vi.fn() }} returnId="ret-m2" />);
  const unlockBtn = await screen.findByText(/Mở khóa/);
  fireEvent.click(unlockBtn);
  await waitFor(() => expect(sessionStorage.getItem(storageKey2)).toBeNull());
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
