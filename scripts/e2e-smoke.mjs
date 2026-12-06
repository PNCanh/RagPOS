#!/usr/bin/env node
// End-to-end smoke test through the API gateway: a fresh tenant per run walks the whole business flow of the SRS.
//
//   node scripts/e2e-smoke.mjs [--base-url http://localhost:8080] [--env-file .env.local-db] [--admin-password ...]
//
// Needs the full compose stack with PAYMENT_MOCK_ENABLED=true (compose.local.yaml default). Exit code 0 = PASS.
import { ApiError, Session, assert, ok, readOptions, rows, run, step, todayIn, waitFor } from "./lib/ragpos-client.mjs";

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

const login = (session, identifier, password) => session.post("/api/auth/login", { identifier, password });

/** New staff: first login with the temporary password, forced change, PIN setup. Returns a signed-in session. */
async function onboardStaff(baseUrl, owner, person) {
  const created = await owner.post("/api/auth/staff", {
    fullName: person.fullName,
    email: person.email,
    phone: person.phone,
    role: person.role,
    temporaryPassword: TEMP_PASSWORD,
    confirmTemporaryPassword: TEMP_PASSWORD,
  }, { expect: [200, 201] });
  assert(created.role === person.role && created.mustChangePassword, `${person.role} được tạo với mật khẩu tạm`);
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
  const approved = await admin.post(`/api/auth/admin/tenants/${registered.tenantId}/approve`);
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
  const category = await owner.post("/api/categories", { categoryName: "Đồ uống" }, { expect: [200, 201] });
  const cola = await owner.post("/api/products", {
    sku: "E2E-COLA", barcode: `893${stamp}1`, productName: "Coca-Cola lon 330ml", categoryId: category.categoryId,
    unitCode: "lon", quantityScale: 0, sellingPrice: 10000, currency: "VND",
  }, { expect: [200, 201] });
  const rice = await owner.post("/api/products", {
    sku: "E2E-RICE", barcode: `893${stamp}2`, productName: "Gạo ST25 (cân)", categoryId: category.categoryId,
    unitCode: "kg", quantityScale: 3, sellingPrice: 32000, currency: "VND",
  }, { expect: [200, 201] });
  await expectError(owner.post("/api/products", {
    sku: "e2e-cola", barcode: `893${stamp}3`, productName: "Trùng SKU", categoryId: category.categoryId,
    unitCode: "lon", quantityScale: 0, sellingPrice: 1000, currency: "VND",
  }), 409, "SKU trùng (không phân biệt hoa thường)");
  const found = rows(await owner.get("/api/products?q=cola"));
  assert(found.some((p) => p.productId === cola.productId), "tìm sản phẩm theo tên");
  await expectError(cashier.session.post("/api/products", { sku: "X", productName: "X", unitCode: "cai", quantityScale: 0, sellingPrice: 1, currency: "VND" }), 403, "Thu ngân tạo sản phẩm");
  ok(`2 sản phẩm, tồn khởi tạo = ${(await owner.get(`/api/inventory/balances/${cola.productId}`)).onHandQuantity}`);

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

  step("FR-INV02/03: Nhập kho idempotent, xuất kho vượt tồn bị từ chối, ngưỡng cảnh báo");
  const key = `e2e:${stamp}:stock-in:cola`;
  const stockIn = { productId: cola.productId, quantity: 20, reason: "Nhập hàng đầu kỳ" };
  const first = await warehouse.session.post("/api/inventory/stock-in", stockIn, { headers: { "Idempotency-Key": key } });
  const replay = await warehouse.session.post("/api/inventory/stock-in", stockIn, { headers: { "Idempotency-Key": key } });
  assert(Number(first.balance.onHandQuantity) === 20 && Number(replay.balance.onHandQuantity) === 20, "gửi lại cùng Idempotency-Key không nhập 2 lần");
  await warehouse.session.post("/api/inventory/stock-in", { productId: rice.productId, quantity: 12.5, reason: "Nhập gạo" }, { headers: { "Idempotency-Key": `e2e:${stamp}:stock-in:rice` } });
  await expectError(warehouse.session.post("/api/inventory/stock-out", { productId: cola.productId, quantity: 25, reason: "Hỏng" }, { headers: { "Idempotency-Key": `e2e:${stamp}:stock-out:over` } }), 409, "xuất 25 khi khả dụng 20");
  await warehouse.session.post("/api/inventory/stock-out", { productId: cola.productId, quantity: 2, reason: "Hàng hỏng" }, { headers: { "Idempotency-Key": `e2e:${stamp}:stock-out:ok` } });
  await owner.put(`/api/inventory/balances/${cola.productId}/minimum`, { minimumQuantity: 30 });
  const low = rows(await owner.get("/api/inventory/balances?lowStock=true"));
  assert(low.some((b) => b.productId === cola.productId), "tồn 18 < ngưỡng 30 → cảnh báo sắp hết");
  await owner.put(`/api/inventory/balances/${cola.productId}/minimum`, { minimumQuantity: 5 });
  const history = rows(await warehouse.session.get(`/api/inventory/transactions?productId=${cola.productId}`));
  assert(history.length >= 2, "lịch sử biến động có nhập và xuất");
  await expectError(cashier.session.post("/api/inventory/stock-in", stockIn, { headers: { "Idempotency-Key": `e2e:${stamp}:cashier` } }), 403, "Thu ngân nhập kho");
  ok("tồn Coca 18, gạo 12.5");

  step("FR-POS01–06: Thu ngân tạo đơn, giảm giá trong chính sách, xác nhận giữ hàng");
  await owner.put("/api/discounts/policy", { maxPercent: 10, maxAmount: 50000 });
  const draft = await cashier.session.post("/api/orders", {}, { headers: { "Idempotency-Key": `e2e:${stamp}:order:1` }, expect: [200, 201] });
  assert(draft.status === "DRAFT" && /^HD-\d{8}-\d{4}$/.test(draft.orderNumber), `số đơn ${draft.orderNumber}`);
  await expectError(cashier.session.put(`/api/orders/${draft.orderId}/customer`, { customerId: "00000000-0000-0000-0000-000000000001" }), 400, "gắn khách không tồn tại");
  const withCustomer = await cashier.session.put(`/api/orders/${draft.orderId}/customer`, { customerId: customer.customerId });
  assert(withCustomer.customerId === customer.customerId, "đơn ghi nhận khách hàng");
  assert((await cashier.session.get(`/api/orders/${draft.orderId}`)).customerId === customer.customerId, "xem đơn thấy customerId");
  await cashier.session.post(`/api/orders/${draft.orderId}/items`, { productId: cola.productId, quantity: 3 });
  let order = await cashier.session.post(`/api/orders/${draft.orderId}/items`, { productId: rice.productId, quantity: 1.5 });
  assert(Number(order.grossAmount) === 3 * 10000 + 1.5 * 32000, `tổng trước giảm ${order.grossAmount}`);
  await expectError(cashier.session.put(`/api/orders/${draft.orderId}/discount`, { type: "PERCENT", value: 15 }), 403, "giảm 15% vượt chính sách 10%");
  order = await cashier.session.put(`/api/orders/${draft.orderId}/discount`, { type: "PERCENT", value: 10 });
  assert(Number(order.discountAmount) === 7800 && Number(order.totalAmount) === 70200, `giảm ${order.discountAmount}, phải thu ${order.totalAmount}`);
  await expectError(cashier.session.post(`/api/orders/${draft.orderId}/confirm`, { expectedTotal: 1 }), 409, "xác nhận với tổng lệch");
  order = await cashier.session.post(`/api/orders/${draft.orderId}/confirm`, { expectedTotal: 70200 });
  assert(order.status === "AWAITING_PAYMENT" && order.reservationId, "đơn chờ thanh toán, đã giữ hàng");
  const reserved = await owner.get(`/api/inventory/balances/${cola.productId}`);
  assert(Number(reserved.reservedQuantity) === 3 && Number(reserved.availableQuantity) === 15, "giữ 3 Coca, khả dụng 15");
  ok(`đơn ${order.orderNumber} = 70.200 đ, giữ hàng tới ${order.reservationExpiresAt}`);

  step("FR-POS07–08: Thanh toán QR giả lập, hoàn tất, trừ kho");
  const checkout = await cashier.session.post(`/api/orders/${draft.orderId}/payments`, { method: "QR" }, { expect: [200, 201] });
  assert(checkout.payment.status === "PENDING" && checkout.payment.qrPayload, "có mã QR chờ thanh toán");
  await admin.fork("mock-bank").post(`/api/payments/${checkout.payment.paymentId}/mock/confirm`).catch(() =>
    cashier.session.post(`/api/payments/${checkout.payment.paymentId}/mock/confirm`));
  const completed = await waitFor("đơn COMPLETED sau khi ngân hàng xác nhận", async () => {
    const view = await cashier.session.get(`/api/orders/${draft.orderId}/payment-status`);
    return view.order.status === "COMPLETED" ? view : null;
  }, { timeoutMs: 60_000, intervalMs: 1_000 });
  assert(completed.payment.status === "SUCCEEDED" && completed.order.stockOperationId, "thanh toán SUCCEEDED, có mã xuất kho");
  const afterSale = await owner.get(`/api/inventory/balances/${cola.productId}`);
  assert(Number(afterSale.onHandQuantity) === 15 && Number(afterSale.reservedQuantity) === 0, "tồn Coca 15, không còn giữ");
  ok(`đơn hoàn tất, tồn Coca ${afterSale.onHandQuantity}`);

  step("FR-REP01–03: Báo cáo doanh thu nhận sự kiện đơn hoàn tất");
  const today = todayIn();
  const revenue = await waitFor("báo cáo có doanh thu 70.200", async () => {
    const report = await owner.get(`/api/reports/revenue?from=${today}&to=${today}&groupBy=day`);
    return Number(report.totals.salesAmount) >= 70200 ? report : null;
  }, { timeoutMs: 90_000, intervalMs: 3_000 });
  assert(revenue.totals.completedOrderCount >= 1, "đếm đơn hoàn tất");
  await expectError(cashier.session.get(`/api/reports/revenue?from=${today}&to=${today}`), 403, "Thu ngân xem báo cáo");
  ok(`doanh thu ngày ${today}: ${revenue.totals.salesAmount}`);

  step("FR-POS11 + FR-INV10: Trả 1 lon, Chủ hộ duyệt, hoàn tiền, kho nhận hàng");
  const colaLine = completed.order.items.find((i) => i.productId === cola.productId);
  await expectError(cashier.session.post("/api/returns", { orderId: draft.orderId, reason: "quá số đã bán", items: [{ orderItemId: colaLine.orderItemId, quantity: 4 }] }), [400, 409], "trả 4 khi chỉ bán 3");
  const returned = await cashier.session.post("/api/returns", { orderId: draft.orderId, reason: "Khách đổi ý", items: [{ orderItemId: colaLine.orderItemId, quantity: 1 }] }, { expect: [200, 201] });
  assert(returned.status === "REQUESTED" && Number(returned.refundAmount) === 9000, `hoàn dự kiến ${returned.refundAmount} (10.000 − 10% giảm)`);
  await expectError(cashier.session.post(`/api/returns/${returned.returnId}/approve`, {}), 403, "Thu ngân tự duyệt trả hàng");
  const approvedReturn = await owner.post(`/api/returns/${returned.returnId}/approve`, {});
  assert(["APPROVED", "PROCESSING"].includes(approvedReturn.status) && approvedReturn.refundId, `Chủ hộ duyệt trả hàng (${approvedReturn.status})`);
  const refunded = await waitFor("hoàn tiền SUCCEEDED", async () => {
    const view = await owner.get(`/api/returns/${returned.returnId}`);
    return view.refundStatus === "SUCCEEDED" ? view : null;
  }, { timeoutMs: 60_000, intervalMs: 1_000 });
  assert(refunded.stockReturnStatus === "PENDING", "hàng chưa về kho");
  const receipt = await warehouse.session.post("/api/inventory/return-receipts", {
    returnId: returned.returnId,
    items: [{ returnItemId: refunded.items[0].returnItemId, sellableQuantity: 1, damagedQuantity: 0 }],
  }, { expect: [200, 201] });
  await warehouse.session.post(`/api/inventory/return-receipts/${receipt.receiptId}/confirm`);
  const received = await waitFor("Sales ghi nhận hàng đã về kho", async () => {
    const view = await owner.get(`/api/returns/${returned.returnId}`);
    return view.stockReturnStatus === "RECEIVED" ? view : null;
  }, { timeoutMs: 30_000, intervalMs: 1_000 });
  assert(received.status === "COMPLETED", "trả hàng COMPLETED khi tiền và hàng đều xong");
  const afterReturn = await owner.get(`/api/inventory/balances/${cola.productId}`);
  assert(Number(afterReturn.onHandQuantity) === 16, "tồn Coca 16 sau khi nhận hàng trả");
  const orderAfter = await owner.get(`/api/orders/${draft.orderId}`);
  assert(orderAfter.status === "PARTIALLY_RETURNED", `đơn ${orderAfter.status}`);
  const withRefund = await waitFor("báo cáo có khoản hoàn 9.000", async () => {
    const report = await owner.get(`/api/reports/revenue?from=${today}&to=${today}&groupBy=day`);
    return Number(report.totals.refundAmount) >= 9000 ? report : null;
  }, { timeoutMs: 90_000, intervalMs: 3_000 });
  ok(`hoàn ${received.refundAmount}, doanh thu thuần ${withRefund.totals.netAmount}`);

  step("FR-INV04: Kho kiểm kê Coca 16 → đếm 15, gửi yêu cầu điều chỉnh");
  const count = await warehouse.session.post("/api/inventory/counts", { productId: cola.productId, countedQuantity: 15, note: "Kiểm kê cuối ngày" }, { expect: [200, 201] });
  assert(Number(count.systemQuantity) === 16 && Number(count.deltaQuantity) === -1, `hệ thống ${count.systemQuantity}, lệch ${count.deltaQuantity}`);
  assert(Number((await owner.get(`/api/inventory/balances/${cola.productId}`)).onHandQuantity) === 16, "kiểm kê không tự thay đổi tồn");
  const adjustment = await warehouse.session.post("/api/inventory/adjustments", { countId: count.countId, reason: "Vỡ 1 lon khi xếp kệ" }, { expect: [200, 201] });
  assert(adjustment.status === "PENDING" && Number(adjustment.deltaQuantity) === -1, "yêu cầu điều chỉnh PENDING");
  await expectError(warehouse.session.post("/api/inventory/adjustments", { productId: cola.productId, delta: -2, reason: "trùng" }), 409, "sản phẩm đã có yêu cầu chờ duyệt");
  await expectError(warehouse.session.post(`/api/inventory/adjustments/${adjustment.adjustmentId}/approve`, {}), 403, "nhân viên kho tự duyệt");
  await expectError(cashier.session.post("/api/inventory/counts", { productId: cola.productId, countedQuantity: 1 }), 403, "Thu ngân kiểm kê");
  const pendingList = rows(await owner.get("/api/inventory/adjustments?status=PENDING"));
  assert(pendingList.some((a) => a.adjustmentId === adjustment.adjustmentId), "Chủ hộ thấy yêu cầu chờ duyệt");
  ok(`phiếu kiểm kê ${count.countId.slice(0, 8)}, yêu cầu ${adjustment.adjustmentId.slice(0, 8)} chờ duyệt`);

  step("FR-POS07 + FR-POS10: Đơn tiền mặt và hủy đơn theo quyền");
  const cash = await cashier.session.post("/api/orders", {}, { headers: { "Idempotency-Key": `e2e:${stamp}:order:2` }, expect: [200, 201] });
  await cashier.session.post(`/api/orders/${cash.orderId}/items`, { productId: cola.productId, quantity: 2 });
  await cashier.session.post(`/api/orders/${cash.orderId}/confirm`, { expectedTotal: 20000 });
  await expectError(cashier.session.post(`/api/orders/${cash.orderId}/payments`, { method: "CASH", cashReceived: 15000 }), 400, "tiền khách đưa thiếu");
  const paidCash = await cashier.session.post(`/api/orders/${cash.orderId}/payments`, { method: "CASH", cashReceived: 50000 }, { expect: [200, 201] });
  assert(paidCash.payment.status === "SUCCEEDED", "tiền mặt ghi nhận ngay");
  await waitFor("đơn tiền mặt COMPLETED", async () => (await cashier.session.get(`/api/orders/${cash.orderId}`)).status === "COMPLETED", { timeoutMs: 30_000, intervalMs: 1_000 });
  const toCancel = await cashier.session.post("/api/orders", {}, { headers: { "Idempotency-Key": `e2e:${stamp}:order:3` }, expect: [200, 201] });
  await cashier.session.post(`/api/orders/${toCancel.orderId}/items`, { productId: cola.productId, quantity: 1 });
  await cashier.session.post(`/api/orders/${toCancel.orderId}/confirm`, { expectedTotal: 10000 });
  await expectError(cashier.session.post(`/api/orders/${toCancel.orderId}/cancel`, { reason: "Khách bỏ" }), 403, "Thu ngân hủy đơn");
  const cancelled = await owner.post(`/api/orders/${toCancel.orderId}/cancel`, { reason: "Khách không mua nữa" });
  assert(cancelled.status === "CANCELLED", "Chủ hộ hủy đơn chờ thanh toán");
  await expectError(owner.post(`/api/orders/${cash.orderId}/cancel`, { reason: "thử" }), 409, "hủy đơn đã thanh toán");
  const freed = await owner.get(`/api/inventory/balances/${cola.productId}`);
  assert(Number(freed.reservedQuantity) === 0 && Number(freed.onHandQuantity) === 14, "giải phóng giữ hàng, tồn Coca 14");
  ok("tiền mặt hoàn tất, hủy đơn giải phóng hàng giữ");

  step("FR-INV05: Chủ hộ duyệt điều chỉnh sau khi đã bán thêm: 14 + (−1) = 13, không ghi đè 15");
  const approvedAdjustment = await owner.post(`/api/inventory/adjustments/${adjustment.adjustmentId}/approve`, { note: "Đã đối chiếu" });
  assert(approvedAdjustment.adjustment.status === "APPROVED" && approvedAdjustment.transaction.movementType === "ADJUSTMENT", "điều chỉnh APPROVED, ghi sổ ADJUSTMENT");
  assert(Number(approvedAdjustment.transaction.onHandBefore) === 14 && Number(approvedAdjustment.balance.onHandQuantity) === 13, `tồn ${approvedAdjustment.balance.onHandQuantity} sau duyệt`);
  const again = await owner.post(`/api/inventory/adjustments/${adjustment.adjustmentId}/approve`, {});
  assert(Number(again.balance.onHandQuantity) === 13, "duyệt lần hai không trừ thêm");
  const adjustmentsLedger = rows(await owner.get(`/api/inventory/transactions?productId=${cola.productId}&type=ADJUSTMENT`));
  assert(adjustmentsLedger.length === 1 && adjustmentsLedger[0].adjustmentId === adjustment.adjustmentId, "đúng một dòng ADJUSTMENT trong lịch sử");
  const ownRequest = await owner.post("/api/inventory/adjustments", { productId: rice.productId, delta: -0.5, reason: "Gạo ẩm" }, { expect: [200, 201] });
  await expectError(owner.post(`/api/inventory/adjustments/${ownRequest.adjustmentId}/approve`, {}), 409, "Chủ hộ tự duyệt yêu cầu của mình");
  const rejected = await owner.post(`/api/inventory/adjustments/${ownRequest.adjustmentId}/reject`, { note: "Chờ kho kiểm kê lại" });
  assert(rejected.status === "REJECTED", "từ chối yêu cầu");
  assert(Number((await owner.get(`/api/inventory/balances/${rice.productId}`)).onHandQuantity) === 11, "tồn gạo 11 không đổi");
  ok(`tồn Coca ${again.balance.onHandQuantity}, yêu cầu tự duyệt bị chặn (409)`);

  step("FR-POS09: Lịch sử đơn theo quyền");
  const own = rows(await cashier.session.get("/api/orders?page=0&size=50"));
  assert(own.length >= 3 && own.every((o) => o.createdBy === cashier.userId), "Thu ngân chỉ thấy đơn của mình");
  const all = await owner.get(`/api/orders?status=CANCELLED&page=0&size=50`);
  assert(rows(all).some((o) => o.orderId === toCancel.orderId), "Chủ hộ lọc được đơn đã hủy");
  const detail = await owner.get(`/api/orders/${draft.orderId}/detail`);
  assert(Array.isArray(detail.history) && detail.history.length >= 3, "chi tiết đơn có nhật ký thay đổi");
  assert(detail.order.customerId === customer.customerId && detail.history.some((h) => h.action === "CUSTOMER_SET"), "chi tiết đơn giữ khách hàng và mốc gắn khách");
  ok(`${own.length} đơn của Thu ngân, chi tiết có ${detail.history.length} mốc`);

  step("FR-KG01–03: Tra cứu và hỏi đáp pháp luật có trích dẫn");
  const search = await cashier.session.get(`/api/law/search?q=${encodeURIComponent("lệ phí môn bài hộ kinh doanh")}`);
  assert(search.total > 0 && search.hits.length > 0, "tra cứu trả về điều khoản");
  const conversation = await cashier.session.post("/api/law/conversations", {}, { expect: [200, 201] });
  const answer = await cashier.session.post(`/api/law/conversations/${conversation.conversationId}/messages`, { content: "Hộ kinh doanh có phải nộp lệ phí môn bài không?" });
  assert(answer.answer.answerStatus === "ANSWERED" && answer.answer.citations.length > 0, `trả lời ${answer.answer.answerStatus} với ${answer.answer.citations.length} trích dẫn (${answer.generator})`);
  const offTopic = await cashier.session.post(`/api/law/conversations/${conversation.conversationId}/messages`, { content: "Hôm nay trời có mưa không?" });
  assert(offTopic.answer.answerStatus === "OUT_OF_SCOPE", "câu hỏi ngoài phạm vi bị từ chối lịch sự");
  const list = await cashier.session.get("/api/law/conversations");
  assert(list.some((c) => c.conversationId === conversation.conversationId && c.messageCount === 4), "lịch sử hội thoại được lưu");
  ok(`${answer.answer.citations.length} trích dẫn, ví dụ ${answer.answer.citations[0].docNumber} ${answer.answer.citations[0].label}`);

  step("FR-AUTH: Khóa nhân sự thu hồi quyền truy cập");
  await owner.post(`/api/auth/staff/${warehouse.userId}/lock`);
  await expectError(login(new Session(baseUrl, "locked"), WAREHOUSE.email, WAREHOUSE.password), 403, "nhân viên bị khóa đăng nhập");
  ok("khóa nhân viên kho");
});
