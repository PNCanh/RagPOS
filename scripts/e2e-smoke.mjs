#!/usr/bin/env node
// End-to-end smoke test through the API gateway: a fresh tenant per run walks the whole business flow of the SRS.
//
//   node scripts/e2e-smoke.mjs [--base-url http://localhost:8080] [--env-file .env] [--admin-password ...]
//
// Needs the compose stack (gateway + auth, product, customer, inventory, order, payment, report; rag-service for the law
// step). Payments are cash only (no QR provider is configured). Exit code 0 = PASS.
// Works against this branch's services: stock moves are vouchers, a count is a session that ends in an adjustment request,
// discounts are per order line (Owner only) and there is no discount policy, no order reopen and no return-receipt confirm.
// Returns use the orderItemId that GET /api/orders/{id} exposes on each item.
import { ApiError, Session, assert, ok, readOptions, rows, run, step, waitFor } from "./lib/ragpos-client.mjs";

const stamp = Date.now().toString().slice(-9);
const TENANT = {
  businessName: `Tạp hóa E2E ${stamp}`,
  taxCode: `9${stamp}`,
  address: "1 Đường Kiểm Thử, Thủ Đức, TP. Hồ Chí Minh",
};
const OWNER = { fullName: "Chủ hộ E2E", email: `owner.${stamp}@e2e.example.com`, phone: `09${stamp.slice(1)}`, password: "Owner@12345" };
const CASHIER = { fullName: "Thu ngân E2E", email: `cashier.${stamp}@e2e.example.com`, phone: `08${stamp.slice(1)}`, role: "SALES_STAFF", password: "Cashier@12345", pin: "246810" };
const WAREHOUSE = { fullName: "Kho E2E", email: `warehouse.${stamp}@e2e.example.com`, phone: `07${stamp.slice(1)}`, role: "WAREHOUSE_STAFF", password: "Warehouse@12345", pin: "135790" };
const TEMP_PASSWORD = "Temp@12345";

async function expectError(promise, status, label) {
  try {
    await promise;
  } catch (error) {
    if (error instanceof ApiError && [].concat(status).includes(error.status)) {
      ok(`${label} → ${error.status} ${error.errorCode ?? ""}`.trim());
      return error;
    }
    throw error;
  }
  throw new Error(`Kiểm tra thất bại: ${label} phải bị từ chối với HTTP ${status}`);
}

const key = (name) => `e2e:${stamp}:${name}`;
const idem = (name) => ({ "Idempotency-Key": key(name) });
const balanceOf = (session, productId) => session.get(`/api/inventory/balances/${productId}`);

const login = (session, identifier, password) => session.post("/api/auth/login", { identifier, password });

/** New staff: first login with the temporary password, forced change, PIN setup. Returns a signed-in session. */
async function onboardStaff(baseUrl, owner, person) {
  const created = await owner.post("/api/auth/staff", {
    fullName: person.fullName,
    email: person.email,
    phone: person.phone,
    roleCode: person.role,
    temporaryPassword: TEMP_PASSWORD,
  }, { expect: [200, 201] });
  assert(created.roleCode === person.role && created.mustChangePassword, `${person.role} được tạo với mật khẩu tạm`);
  const session = new Session(baseUrl, person.role);
  const first = await login(session, person.email, TEMP_PASSWORD);
  assert(first.user.mustChangePassword, "đăng nhập lần đầu yêu cầu đổi mật khẩu");
  await session.post("/api/auth/password/change", { currentPassword: TEMP_PASSWORD, newPassword: person.password, confirmNewPassword: person.password });
  await login(session, person.email, person.password);
  const me = await session.get("/api/auth/me");
  assert(me.mustSetupPin, "sau khi đổi mật khẩu phải thiết lập PIN");
  await session.post("/api/auth/pin/setup", { pin: person.pin, confirmPin: person.pin });
  ok(`${person.role} ${person.email}: đổi mật khẩu, thiết lập PIN`);
  return { session, userId: created.userId };
}

run(async () => {
  const { baseUrl, adminPassword, adminEmail } = readOptions();
  console.log(`E2E smoke RagPOS qua ${baseUrl} (tenant ${TENANT.businessName})`);
  const today = new Date();
  const day = (offset) => new Date(today.getTime() + offset * 86_400_000).toISOString().slice(0, 10);
  const window = `from=${day(-1)}&to=${day(1)}`; // a day either side: the server and tenant time zones may differ from this machine's

  step("FR-AUTH: Đăng ký hộ kinh doanh, Admin phê duyệt");
  const owner = new Session(baseUrl, "owner");
  const registered = await owner.post("/api/auth/register", {
    ...TENANT, ...OWNER, confirmPassword: OWNER.password,
  }, { expect: [200, 201] });
  assert(registered.status === "PENDING", "tenant mới ở trạng thái PENDING");
  await expectError(login(owner, OWNER.email, OWNER.password), 403, "Chủ hộ đăng nhập khi chưa duyệt");
  const admin = new Session(baseUrl, "admin");
  await login(admin, adminEmail, adminPassword);
  const pending = await admin.get("/api/auth/admin/tenants?status=PENDING");
  assert(pending.some((t) => t.tenantId === registered.tenantId), "tenant xuất hiện trong danh sách chờ duyệt");
  const approved = await admin.post(`/api/auth/admin/tenants/${registered.tenantId}/approve`, {});
  assert(approved.status === "ACTIVE", "tenant ACTIVE sau khi duyệt");
  const ownerLogin = await login(owner, OWNER.email, OWNER.password);
  assert(ownerLogin.user.role === "OWNER", "Chủ hộ đăng nhập được");
  const tenantId = ownerLogin.user.tenantId;
  ok(`tenant ${tenantId} ACTIVE, Chủ hộ đăng nhập`);

  step("FR-AUTH: Tạo nhân sự, đổi mật khẩu lần đầu, PIN");
  const cashier = await onboardStaff(baseUrl, owner, CASHIER);
  const warehouse = await onboardStaff(baseUrl, owner, WAREHOUSE);
  const posStaff = await owner.get("/api/auth/pos/staff");
  assert(posStaff.some((s) => s.userId === cashier.userId), "Thu ngân có trong danh sách chọn nhanh PIN");
  const device = owner.fork("pos-device");
  const pinLogin = await device.post("/api/auth/login/pin", { tenantId, userId: cashier.userId, pin: CASHIER.pin });
  assert(pinLogin.user.userId === cashier.userId && pinLogin.user.role === "SALES_STAFF", "đăng nhập PIN đổi sang Thu ngân");
  await expectError(owner.fork("pos-device-2").post("/api/auth/login/pin", { tenantId, userId: cashier.userId, pin: "000000" }), 401, "PIN sai");
  ok("đăng nhập nhanh bằng PIN trên thiết bị đã có phiên");

  step("FR-PRODUCT: Danh mục và sản phẩm");
  const category = await owner.post("/api/categories", { categoryName: "Đồ uống" }, { headers: idem("category"), expect: [200, 201] });
  const cola = await owner.post("/api/products", {
    sku: "E2E-COLA", barcode: `893${stamp}1`, productName: "Coca-Cola lon 330ml", categoryId: category.categoryId,
    unitCode: "lon", sellingPrice: 10000,
  }, { headers: idem("product:cola"), expect: [200, 201] });
  const rice = await owner.post("/api/products", {
    sku: "E2E-RICE", barcode: `893${stamp}2`, productName: "Gạo ST25 (cân)", categoryId: category.categoryId,
    unitCode: "kg", sellingPrice: 32000,
  }, { headers: idem("product:rice"), expect: [200, 201] });
  assert(rice.quantityScale === 3 && cola.quantityScale === 0, "đơn vị kg cho phép 3 số lẻ, lon thì không");
  await expectError(owner.post("/api/products", {
    sku: "e2e-cola", barcode: `893${stamp}3`, productName: "Trùng SKU", categoryId: category.categoryId,
    unitCode: "lon", sellingPrice: 1000,
  }, { headers: idem("product:dup") }), 409, "SKU trùng (không phân biệt hoa thường)");
  const found = rows(await owner.get("/api/products?q=cola"));
  assert(found.some((p) => p.productId === cola.productId), "tìm sản phẩm theo tên");
  await expectError(cashier.session.post("/api/products", { sku: "X", productName: "X", unitCode: "cai", sellingPrice: 1 }, { headers: idem("product:cashier") }), 403, "Thu ngân tạo sản phẩm");
  ok("2 sản phẩm (lon, kg)");

  step("SRS 2.2.3: Hồ sơ khách hàng, số điện thoại duy nhất theo hộ, Thu ngân chỉ tra cứu");
  const customerPhone = `091${stamp.slice(2)}`;
  const customer = await owner.post("/api/customers", {
    fullName: "Khách E2E Nguyễn Thị Bích", phone: `${customerPhone.slice(0, 4)} ${customerPhone.slice(4)}`, email: `bich.${stamp}@e2e.example.com`, address: "5 Đường Kiểm Thử",
  }, { expect: [200, 201] });
  assert(customer.phone === customerPhone && customer.status === "ACTIVE", `số điện thoại chuẩn hóa ${customer.phone}`);
  await expectError(owner.post("/api/customers", { fullName: "Trùng số", phone: customerPhone }), 409, "khách trùng số điện thoại");
  await expectError(owner.post("/api/customers", { fullName: "Sai số", phone: "12ab" }), 400, "số điện thoại không hợp lệ");
  const byPhone = rows(await cashier.session.get(`/api/customers?phone=${customerPhone}`));
  assert(byPhone.length === 1 && byPhone[0].customerId === customer.customerId, "Thu ngân tra khách theo số điện thoại");
  const byName = rows(await cashier.session.get(`/api/customers?q=${encodeURIComponent("bích")}`));
  assert(byName.some((c) => c.customerId === customer.customerId), "tìm khách theo tên");
  await expectError(cashier.session.post("/api/customers", { fullName: "X" }), 403, "Thu ngân tạo khách hàng");
  const updated = await owner.put(`/api/customers/${customer.customerId}`, { address: "6 Đường Kiểm Thử" });
  assert(updated.address === "6 Đường Kiểm Thử" && updated.phone === customerPhone, "sửa địa chỉ, giữ số điện thoại");
  ok(`khách ${customer.fullName} (${customer.phone})`);

  step("FR-INV02/03: Phiếu nhập kho idempotent, xuất kho vượt tồn bị từ chối, ngưỡng cảnh báo");
  const stockIn = { reasonCode: "NEW_PURCHASE", sourceName: "NCC E2E", note: "Nhập hàng đầu kỳ", lines: [{ productId: cola.productId, quantity: 20 }] };
  const first = await warehouse.session.post("/api/inventory/vouchers/stock-in", stockIn, { headers: idem("stock-in:cola"), expect: 201 });
  const replay = await warehouse.session.post("/api/inventory/vouchers/stock-in", stockIn, { headers: idem("stock-in:cola"), expect: [200, 201] });
  assert(Number(first.lines[0].afterOnHand) === 20 && replay.voucherId === first.voucherId, "gửi lại cùng Idempotency-Key trả lại phiếu cũ");
  assert(Number((await balanceOf(owner, cola.productId)).onHandQuantity) === 20, "gửi lại cùng Idempotency-Key không nhập 2 lần");
  await warehouse.session.post("/api/inventory/vouchers/stock-in", { reasonCode: "NEW_PURCHASE", note: "Nhập gạo", lines: [{ productId: rice.productId, quantity: 12.5 }] }, { headers: idem("stock-in:rice") });
  await expectError(warehouse.session.post("/api/inventory/vouchers/stock-out", { reasonCode: "DAMAGED", reasonDetail: "Hỏng", lines: [{ productId: cola.productId, quantity: 25 }] }, { headers: idem("stock-out:over") }), 409, "xuất 25 khi khả dụng 20");
  await warehouse.session.post("/api/inventory/vouchers/stock-out", { reasonCode: "DAMAGED", reasonDetail: "Hàng hỏng", lines: [{ productId: cola.productId, quantity: 2 }] }, { headers: idem("stock-out:ok") });
  await owner.put(`/api/inventory/balances/${cola.productId}/threshold`, { minimumQuantity: 30 }, { headers: idem("threshold:30") });
  const low = rows(await owner.get("/api/inventory/balances?underThreshold=true"));
  assert(low.some((b) => b.productId === cola.productId), "tồn 18 < ngưỡng 30 → cảnh báo sắp hết");
  await owner.put(`/api/inventory/balances/${cola.productId}/threshold`, { minimumQuantity: 5 }, { headers: idem("threshold:5") });
  const history = rows(await warehouse.session.get(`/api/inventory/ledger/stock?productId=${cola.productId}`));
  assert(history.length >= 2, "sổ biến động có nhập và xuất");
  await expectError(cashier.session.post("/api/inventory/vouchers/stock-in", stockIn, { headers: idem("stock-in:cashier") }), 403, "Thu ngân nhập kho");
  ok("tồn Coca 18, gạo 12.5");

  step("FR-POS01–06: Thu ngân tạo đơn, giảm giá theo dòng, xác nhận giữ hàng");
  const draft = await cashier.session.post("/api/orders", undefined, { headers: idem("order:1"), expect: [200, 201] });
  assert(draft.orderNumber && draft.createdBy === cashier.userId, `số đơn ${draft.orderNumber}`);
  assert((await cashier.session.get(`/api/orders/${draft.orderId}`)).status === "DRAFT", "đơn mới ở trạng thái DRAFT");
  await expectError(cashier.session.put(`/api/orders/${draft.orderId}/customer`, { customerId: "00000000-0000-0000-0000-000000000001" }), [400, 404, 409], "gắn khách không tồn tại");
  const withCustomer = await cashier.session.put(`/api/orders/${draft.orderId}/customer`, { customerId: customer.customerId });
  assert(withCustomer.customerId === customer.customerId, "đơn ghi nhận khách hàng");
  assert((await cashier.session.get(`/api/orders/${draft.orderId}/customer`)).customerId === customer.customerId, "xem đơn thấy customerId");
  await cashier.session.post(`/api/orders/${draft.orderId}/items`, { productId: cola.productId, quantity: 2 });
  await cashier.session.patch(`/api/orders/${draft.orderId}/items/${cola.productId}`, { quantity: 3 });
  await cashier.session.post(`/api/orders/${draft.orderId}/items`, { productId: rice.productId, quantity: 2 });
  await cashier.session.request("DELETE", `/api/orders/${draft.orderId}/items/${rice.productId}`);
  await cashier.session.post(`/api/orders/${draft.orderId}/items`, { productId: rice.productId, quantity: 1.5 });
  let order = await cashier.session.get(`/api/orders/${draft.orderId}`);
  assert(Number(order.grossAmount) === 3 * 10000 + 1.5 * 32000, `tổng trước giảm ${order.grossAmount}`);
  await expectError(cashier.session.put(`/api/orders/${draft.orderId}/items/${cola.productId}/discount`, { amount: 30001 }), 400, "giảm quá giá trị dòng");
  await cashier.session.put(`/api/orders/${draft.orderId}/items/${cola.productId}/discount`, { amount: 3000 });
  order = await cashier.session.get(`/api/orders/${draft.orderId}`);
  assert(Number(order.discountAmount) === 3000 && Number(order.totalAmount) === 75000, `giảm ${order.discountAmount}, phải thu ${order.totalAmount}`);
  await cashier.session.post(`/api/orders/${draft.orderId}/confirm`, undefined, { expect: 204 });
  order = await cashier.session.get(`/api/orders/${draft.orderId}`);
  assert(order.status === "AWAITING_PAYMENT", "đơn chờ thanh toán");
  const reserved = await balanceOf(owner, cola.productId);
  assert(Number(reserved.reservedQuantity) === 3 && Number(reserved.availableQuantity) === 15, "giữ 3 Coca, khả dụng 15");
  ok(`đơn ${order.orderNumber} = 75.000 đ, đã giữ hàng`);

  step("FR-POS07–08: Thanh toán tiền mặt, hoàn tất, trừ kho");
  await cashier.session.post(`/api/orders/${draft.orderId}/payments/cash`, { cashReceived: 100000 }, { headers: idem("cash:1"), expect: 204 });
  const completed = await cashier.session.get(`/api/orders/${draft.orderId}`);
  assert(completed.status === "COMPLETED", "đơn COMPLETED sau khi thu tiền mặt");
  const saleReceipt = await cashier.session.get(`/api/orders/${draft.orderId}/receipt`);
  assert(Number(saleReceipt.cashChange) === 25000, `tiền thừa ${saleReceipt.cashChange}`);
  const afterSale = await balanceOf(owner, cola.productId);
  assert(Number(afterSale.onHandQuantity) === 15 && Number(afterSale.reservedQuantity) === 0, "tồn Coca 15, không còn giữ");
  ok(`đơn hoàn tất, tồn Coca ${afterSale.onHandQuantity}`);
  let colaStock = 15;

  step("FR-REP01–03: Báo cáo doanh thu nhận sự kiện đơn hoàn tất");
  const revenue = await waitFor("báo cáo có doanh thu 75.000", async () => {
    const report = await owner.get(`/api/reports/revenue?${window}&groupBy=day`);
    return Number(report.totals.salesAmount) >= 75000 ? report : null;
  }, { timeoutMs: 90_000, intervalMs: 3_000 });
  assert(revenue.totals.completedOrderCount >= 1, "đếm đơn hoàn tất");
  await expectError(cashier.session.get(`/api/reports/revenue?${window}`), 403, "Thu ngân xem báo cáo");
  ok(`doanh thu: ${revenue.totals.salesAmount}`);

  step("FR-POS11 + FR-INV10: Trả 1 lon, Chủ hộ duyệt, hoàn tiền, kho nhận hàng");
  const colaLine = order.items.find((i) => i.productId === cola.productId);
  assert(colaLine?.orderItemId, "GET /api/orders/{id} trả orderItemId cho từng dòng");
  {
    await expectError(cashier.session.post("/api/returns", { orderId: draft.orderId, reason: "quá số đã bán", items: [{ orderItemId: colaLine.orderItemId, quantity: 4 }] }, { headers: idem("return:over") }), [400, 409], "trả 4 khi chỉ bán 3");
    const returned = await cashier.session.post("/api/returns", { orderId: draft.orderId, reason: "Khách đổi ý", items: [{ orderItemId: colaLine.orderItemId, quantity: 1 }] }, { headers: idem("return:1"), expect: [200, 201] });
    assert(returned.status === "REQUESTED" && Number(returned.refundAmount) === 9000, `hoàn dự kiến ${returned.refundAmount} (10.000 − 1/3 của 3.000 giảm)`);
    await expectError(cashier.session.post(`/api/returns/${returned.returnId}/approve`, {}), 403, "Thu ngân tự duyệt trả hàng");
    const approvedReturn = await owner.post(`/api/returns/${returned.returnId}/approve`, {});
    assert(["APPROVED", "PROCESSING", "COMPLETED"].includes(approvedReturn.status) && approvedReturn.refundId, `Chủ hộ duyệt trả hàng (${approvedReturn.status})`);
    const refunded = await waitFor("hoàn tiền SUCCEEDED", async () => {
      const view = await owner.get(`/api/returns/${returned.returnId}`);
      return view.refundStatus === "SUCCEEDED" ? view : null;
    }, { timeoutMs: 60_000, intervalMs: 1_000 });
    const receiptBody = { returnId: returned.returnId, lines: [{ returnItemId: refunded.items[0].returnItemId, sellableQuantity: 1, damagedQuantity: 0 }] };
    await expectError(cashier.session.post("/api/inventory/return-receipts", receiptBody, { headers: idem("receipt:cashier") }), 403, "Thu ngân nhận hàng trả vào kho");
    await warehouse.session.post("/api/inventory/return-receipts", receiptBody, { headers: idem("receipt:1"), expect: 201 });
    await warehouse.session.post("/api/inventory/return-receipts", receiptBody, { headers: idem("receipt:1"), expect: [200, 201] });
    const received = await waitFor("trả hàng COMPLETED khi tiền và hàng đều xong", async () => {
      const view = await owner.get(`/api/returns/${returned.returnId}`);
      return view.status === "COMPLETED" ? view : null;
    }, { timeoutMs: 30_000, intervalMs: 1_000 });
    assert(received.stockReturnStatus === "RECEIVED", "Sales ghi nhận hàng đã về kho");
    colaStock += 1;
    assert(Number((await balanceOf(owner, cola.productId)).onHandQuantity) === colaStock, `tồn Coca ${colaStock} sau khi nhận hàng trả, gửi lại phiếu không nhập hai lần`);
    const orderAfter = await owner.get(`/api/orders/${draft.orderId}`);
    assert(orderAfter.status === "PARTIALLY_RETURNED", `đơn ${orderAfter.status}`);
    const withRefund = await waitFor("báo cáo có khoản hoàn 9.000", async () => {
      const report = await owner.get(`/api/reports/revenue?${window}&groupBy=day`);
      return Number(report.totals.refundAmount) >= 9000 ? report : null;
    }, { timeoutMs: 90_000, intervalMs: 3_000 });
    ok(`hoàn ${received.refundAmount}, doanh thu thuần ${withRefund.totals.netAmount}`);
  }

  step("FR-INV04: Kho kiểm kê Coca theo phiên, lệch -1, gửi yêu cầu điều chỉnh");
  const session = await warehouse.session.post("/api/inventory/counts/sessions", { productId: cola.productId }, { headers: idem("count:cola:open"), expect: 201 });
  assert(session.status === "OPEN", "mở phiên kiểm kê");
  await expectError(cashier.session.post("/api/inventory/counts/sessions", { productId: cola.productId }, { headers: idem("count:cashier") }), 403, "Thu ngân kiểm kê");
  const preview = await warehouse.session.post(`/api/inventory/counts/sessions/${session.sessionId}/preview`, { actualQuantity: colaStock - 1 });
  assert(Number(preview.deltaQuantity) === -1 && preview.reasonRequired, `xem trước: lệch ${preview.deltaQuantity}, cần lý do`);
  const count = await warehouse.session.post(`/api/inventory/counts/sessions/${session.sessionId}/submit`,
    { actualQuantity: colaStock - 1, reasonCode: "DAMAGED", note: "Vỡ 1 lon khi xếp kệ" }, { headers: idem("count:cola:submit"), expect: 201 });
  assert(Number(count.systemQuantity) === colaStock && Number(count.deltaQuantity) === -1, `hệ thống ${count.systemQuantity}, lệch ${count.deltaQuantity}`);
  assert(count.adjustmentId && count.adjustmentStatus === "PENDING", "yêu cầu điều chỉnh PENDING");
  assert(Number((await balanceOf(owner, cola.productId)).onHandQuantity) === colaStock, "kiểm kê không tự thay đổi tồn");
  await expectError(warehouse.session.post(`/api/inventory/adjustments/${count.adjustmentId}/approve`, undefined, { headers: idem("adjust:warehouse") }), 403, "nhân viên kho tự duyệt");
  const pendingList = rows(await owner.get("/api/inventory/adjustments?status=PENDING"));
  assert(pendingList.some((a) => a.adjustmentId === count.adjustmentId), "Chủ hộ thấy yêu cầu chờ duyệt");
  ok(`phiên ${session.sessionId.slice(0, 8)}, yêu cầu ${count.adjustmentId.slice(0, 8)} chờ duyệt`);

  step("XN-AUTH-05: Chủ hộ duy nhất kiểm kê lệch, Auth xác nhận không có Chủ hộ khác để duyệt");
  const riceStock = Number((await balanceOf(owner, rice.productId)).onHandQuantity);
  const ownerSession = await owner.post("/api/inventory/counts/sessions", { productId: rice.productId }, { headers: idem("count:rice:owner-open"), expect: 201 });
  const ownerCount = await owner.post(`/api/inventory/counts/sessions/${ownerSession.sessionId}/submit`,
    { actualQuantity: riceStock - 1, reasonCode: "LOST", note: "Chủ hộ tự đếm" }, { headers: idem("count:rice:owner-submit"), expect: 201 });
  assert(!ownerCount.adjustmentId && ownerCount.approvalBlockedReason === "NO_OTHER_OWNER_APPROVER",
    `không tạo điều chỉnh, lý do ${ownerCount.approvalBlockedReason}`);
  assert(Number((await balanceOf(owner, rice.productId)).onHandQuantity) === riceStock, "kiểm kê của Chủ hộ không đổi tồn");
  ok("số đếm được lưu, điều chỉnh bị chặn vì không có Chủ hộ khác");

  step("FR-POS07 + FR-POS10: Đơn tiền mặt có giảm giá hóa đơn và hủy đơn theo quyền");
  const cash = await cashier.session.post("/api/orders", undefined, { headers: idem("order:2"), expect: [200, 201] });
  await cashier.session.post(`/api/orders/${cash.orderId}/items`, { productId: cola.productId, quantity: 2 });
  await expectError(cashier.session.put(`/api/orders/${cash.orderId}/discount`, { type: "AMOUNT", value: 20001 }), 409, "giảm hóa đơn vượt tổng");
  await cashier.session.put(`/api/orders/${cash.orderId}/discount`, { type: "PERCENT", value: 10 }, { expect: 204 });
  const discounted = await cashier.session.get(`/api/orders/${cash.orderId}`);
  assert(Number(discounted.orderDiscountAmount) === 2000 && Number(discounted.totalAmount) === 18000
    && discounted.items.every((i) => Number(i.orderDiscountShare) > 0), `giảm hóa đơn ${discounted.orderDiscountAmount}, phải thu ${discounted.totalAmount}`);
  const salesBefore = Number((await owner.get(`/api/reports/revenue?${window}&groupBy=day`)).totals.salesAmount);
  await cashier.session.post(`/api/orders/${cash.orderId}/confirm`);
  await expectError(owner.put(`/api/orders/${cash.orderId}/discount`, { type: "PERCENT", value: 5 }), 409, "sửa giảm giá sau khi xác nhận");
  await expectError(cashier.session.post(`/api/orders/${cash.orderId}/payments/cash`, { cashReceived: 15000 }, { headers: idem("cash:2") }), 400, "tiền khách đưa thiếu");
  await cashier.session.post(`/api/orders/${cash.orderId}/payments/cash`, { cashReceived: 50000 }, { headers: idem("cash:2"), expect: 204 });
  await waitFor("đơn tiền mặt COMPLETED", async () => (await cashier.session.get(`/api/orders/${cash.orderId}`)).status === "COMPLETED", { timeoutMs: 30_000, intervalMs: 1_000 });
  const receipt = await cashier.session.get(`/api/orders/${cash.orderId}/receipt`);
  assert(Number(receipt.totalAmount) === 18000 && Number(receipt.cashChange) === 32000, `biên lai: thu ${receipt.totalAmount}, thối ${receipt.cashChange}`);
  await waitFor("báo cáo tăng đúng 18.000 sau giảm giá", async () => {
    const report = await owner.get(`/api/reports/revenue?${window}&groupBy=day`);
    return Number(report.totals.salesAmount) === salesBefore + 18000 ? report : null;
  }, { timeoutMs: 60_000, intervalMs: 1_000 });
  colaStock -= 2;
  const toCancel = await cashier.session.post("/api/orders", undefined, { headers: idem("order:3"), expect: [200, 201] });
  await cashier.session.post(`/api/orders/${toCancel.orderId}/items`, { productId: cola.productId, quantity: 1 });
  await cashier.session.post(`/api/orders/${toCancel.orderId}/confirm`);
  await expectError(cashier.session.post(`/api/orders/${toCancel.orderId}/cancel`, { reason: "Khách bỏ" }), 403, "Thu ngân hủy đơn");
  await owner.post(`/api/orders/${toCancel.orderId}/cancel`, { reason: "Khách không mua nữa" }, { expect: 204 });
  assert((await owner.get(`/api/orders/${toCancel.orderId}`)).status === "CANCELLED", "Chủ hộ hủy đơn chờ thanh toán");
  await expectError(owner.post(`/api/orders/${cash.orderId}/cancel`, { reason: "thử" }), 409, "hủy đơn đã thanh toán");
  const freed = await balanceOf(owner, cola.productId);
  assert(Number(freed.reservedQuantity) === 0 && Number(freed.onHandQuantity) === colaStock, `giải phóng giữ hàng, tồn Coca ${colaStock}`);
  ok("giảm hóa đơn 10%: thu 18.000, báo cáo khớp; hủy đơn giải phóng hàng giữ");

  step(`FR-INV05: Chủ hộ duyệt điều chỉnh sau khi đã bán thêm: ${colaStock} + (−1) = ${colaStock - 1}, không ghi đè số đếm`);
  const approvedAdjustment = await owner.post(`/api/inventory/adjustments/${count.adjustmentId}/approve`, undefined, { headers: idem("adjust:approve") });
  assert(approvedAdjustment.status === "APPROVED" && approvedAdjustment.transactionId, "điều chỉnh APPROVED, có giao dịch kho");
  assert(Number(approvedAdjustment.onHandBefore) === colaStock && Number(approvedAdjustment.onHandAfter) === colaStock - 1, `tồn ${approvedAdjustment.onHandAfter} sau duyệt`);
  const again = await owner.post(`/api/inventory/adjustments/${count.adjustmentId}/approve`, undefined, { headers: idem("adjust:approve") });
  assert(again.replayed && Number(again.onHandAfter) === colaStock - 1, "duyệt lần hai (cùng khóa) không trừ thêm");
  const adjustmentsLedger = rows(await owner.get(`/api/inventory/ledger/stock?productId=${cola.productId}&movementType=ADJUSTMENT`));
  assert(adjustmentsLedger.length === 1, "đúng một dòng ADJUSTMENT trong sổ kho");
  const riceSession = await warehouse.session.post("/api/inventory/counts/sessions", { productId: rice.productId }, { headers: idem("count:rice:open"), expect: 201 });
  const riceCount = await warehouse.session.post(`/api/inventory/counts/sessions/${riceSession.sessionId}/submit`,
    { actualQuantity: 10.5, reasonCode: "UNKNOWN" }, { headers: idem("count:rice:submit"), expect: 201 });
  assert(Number(riceCount.deltaQuantity) === -0.5 && riceCount.adjustmentId, "kiểm kê gạo lệch -0.5, có yêu cầu điều chỉnh");
  const rejected = await owner.post(`/api/inventory/adjustments/${riceCount.adjustmentId}/reject`, { decisionReason: "Chờ kho kiểm kê lại" }, { headers: idem("adjust:reject") });
  assert(rejected.status === "REJECTED", "từ chối yêu cầu");
  assert(Number((await balanceOf(owner, rice.productId)).onHandQuantity) === 11, "tồn gạo 11 không đổi");
  ok(`tồn Coca ${again.onHandAfter}, yêu cầu của gạo bị từ chối`);

  step("FR-POS09: Lịch sử đơn theo quyền");
  const own = rows(await cashier.session.get("/api/orders?page=0&size=50"));
  assert(own.length >= 3 && own.every((o) => o.createdBy === cashier.userId), "Thu ngân chỉ thấy đơn của mình");
  const all = await owner.get("/api/orders?status=CANCELLED&page=0&size=50");
  assert(rows(all).some((o) => o.orderId === toCancel.orderId), "Chủ hộ lọc được đơn đã hủy");
  const orderHistory = await owner.get(`/api/orders/${draft.orderId}/history`);
  assert(Array.isArray(orderHistory) && orderHistory.length >= 3, "đơn có nhật ký thay đổi");
  ok(`${own.length} đơn của Thu ngân, đơn đầu có ${orderHistory.length} mốc`);

  step("FR-KG01–03: Chủ hộ tải văn bản pháp luật lên, nhân viên hỏi đáp có trích dẫn");
  const ragUp = await owner.get("/api/knowledge/documents").then(() => true, (error) => {
    if (error instanceof ApiError && error.status >= 500) return false; // gateway answers 5xx when rag-service is not part of the stack
    throw error;
  });
  if (!ragUp) {
    ok("BỎ QUA: rag-service không chạy trong stack này");
  } else {
    const text = "Lệ phí môn bài\nHộ kinh doanh có doanh thu từ 100 triệu đồng/năm trở xuống được miễn lệ phí môn bài.\n";
    const uploaded = await owner.request("POST", `/api/knowledge/documents?fileName=le-phi-mon-bai-${stamp}.txt&category=LAW`, {
      raw: { body: new TextEncoder().encode(text), contentType: "application/octet-stream" }, expect: 201,
    });
    assert(uploaded.category === "LAW" && uploaded.chunkCount > 0, "tải lên văn bản pháp luật");
    const conversation = await cashier.session.post("/api/law/conversations", {}, { expect: [200, 201] });
    const answer = await cashier.session.post(`/api/law/conversations/${conversation.conversationId}/messages`, { content: "Hộ kinh doanh có phải nộp lệ phí môn bài không?" });
    assert(answer.answer.citations.some((c) => c.documentId === uploaded.documentId), `trả lời trích dẫn tệp vừa tải (${answer.generator})`);
    const list = await cashier.session.get("/api/law/conversations");
    assert(rows(list).some((c) => c.conversationId === conversation.conversationId), "hội thoại được lưu");
    ok(`${answer.answer.citations.length} trích dẫn, ví dụ ${answer.answer.citations[0].title}`);
  }

  step("FR-AUTH: Khóa nhân sự thu hồi quyền truy cập");
  await owner.post(`/api/auth/staff/${warehouse.userId}/lock`);
  await expectError(login(new Session(baseUrl, "locked"), WAREHOUSE.email, WAREHOUSE.password), 403, "nhân viên bị khóa đăng nhập");
  ok("khóa nhân viên kho");
});
