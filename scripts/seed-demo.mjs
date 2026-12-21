#!/usr/bin/env node
// Demo data for a local RagPOS stack, created through the public API so every rule of the services applies.
// Idempotent: run it again and existing tenant, staff, categories, products and stock are left alone.
//
//   node scripts/seed-demo.mjs [--base-url http://localhost:8080] [--env-file .env.local-db] [--admin-password ...]
//
// Result: tenant "Tạp hóa Hoa Mai" (ACTIVE) with Chủ hộ, Quản lý, Thu ngân and Nhân viên kho (passwords below, PIN
// for the three staff), 1 category, 10 products with opening stock and low-stock thresholds, 4 customers, and 15
// completed cash orders sold by the cashier (some with line or invoice discounts set by the Owner). Orders are
// completed at the time the seed runs, so they all land on that day in the reports. Sales take BK-009 and BK-010
// under their thresholds so the dashboard shows stock alerts.
// Not seeded: the discount policy (this backend has none; line discounts are set per order by the Owner).
import { ApiError, Session, assert, ok, readOptions, rows, run, step, todayIn, waitFor } from "./lib/ragpos-client.mjs";

export const DEMO = {
  tenant: {
    businessName: "Tạp hóa Hoa Mai",
    taxCode: "8812345678",
    address: "12 Nguyễn Văn Cừ, Phường An Khánh, TP. Hồ Chí Minh",
  },
  owner: { fullName: "Nguyễn Thị Hoa", email: "owner.hoa@example.com", phone: "0901234567", password: "Owner@12345" },
  staff: [
    { fullName: "Trần Thị Lan", email: "manager.lan@example.com", phone: "0901234568", role: "MANAGER", password: "Manager@12345", pin: "123456" },
    { fullName: "Lê Văn Minh", email: "cashier.minh@example.com", phone: "0901234569", role: "SALES_STAFF", password: "Cashier@12345", pin: "234567" },
    { fullName: "Phạm Văn Tuấn", email: "warehouse.tuan@example.com", phone: "0901234570", role: "WAREHOUSE_STAFF", password: "Warehouse@12345", pin: "345678" },
  ],
  temporaryPassword: "Temp@12345",
  categories: ["Bánh kẹo"],
  // Regular customers the cashier can attach at checkout (phone is the idempotency key, unique per tenant).
  customers: [
    { fullName: "Nguyễn Thị Bích", phone: "0912345001", email: "bich.nguyen@example.com", address: "25 Trần Hưng Đạo, Phường Cầu Ông Lãnh" },
    { fullName: "Trần Văn Khoa", phone: "0912345002", email: "", address: "8 Lý Thường Kiệt, Phường Bến Thành" },
    { fullName: "Lê Thị Mai", phone: "0912345003", email: "mai.le@example.com", address: "" },
    { fullName: "Phạm Quốc Huy", phone: "0912345004", email: "", address: "140 Nguyễn Văn Cừ, Phường An Khánh" },
  ],
};

// [sku, barcode, name, category, unit, price, opening stock, minimum]
// The unit is one of the 10 fixed product-service codes (cai, chai, lon, hop, goi, tui, thung, bo, kg, lit); kg is the
// only one here that allows decimals (scale 3). The pack is part of the name, e.g. "lốc 10" is unit bo.
const PRODUCTS = [
  ["BK-001", "8934588110016", "Bánh quy Oreo kem vani 133g", "Bánh kẹo", "goi", 18000, 48, 12],
  ["BK-002", "8934588110023", "Bánh ChocoPie Orion hộp 12 cái", "Bánh kẹo", "hop", 59000, 24, 6],
  ["BK-003", "8934588110030", "Bánh quy bơ sữa Cosy 132g", "Bánh kẹo", "goi", 19000, 36, 8],
  ["BK-004", "8934588110047", "Bánh quy AFC vị rau 200g", "Bánh kẹo", "hop", 32000, 24, 6],
  ["BK-005", "8934588110054", "Bánh xốp KitKat 4 thanh 35g", "Bánh kẹo", "goi", 23000, 48, 12],
  ["BK-006", "8934588110061", "Kẹo sữa Alpenliebe caramel 120g", "Bánh kẹo", "tui", 18000, 40, 10],
  ["BK-007", "8934588110078", "Kẹo nhai Mentos bạc hà thỏi 37g", "Bánh kẹo", "goi", 10000, 60, 15],
  ["BK-008", "8934588110085", "Kẹo ngậm Halls bạc hà thỏi 34g", "Bánh kẹo", "goi", 12000, 48, 12],
  ["BK-009", "8934588110092", "Bánh quy bơ Danisa hộp thiếc 454g", "Bánh kẹo", "hop", 145000, 12, 3],
  ["BK-010", "8934588110108", "Kẹo dừa Bến Tre vị sầu riêng 250g", "Bánh kẹo", "goi", 35000, 20, 5],
];

// Orders sold by the cashier: customer (index in DEMO.customers or null), lines [sku, quantity, line discount],
// invoice discount set by the Owner. Each order has its own Idempotency-Key, so a rerun resumes or skips it.
const ORDERS = [
  { customer: null, lines: [["BK-001", 2], ["BK-007", 3]] },
  { customer: 0, lines: [["BK-002", 1], ["BK-009", 2]], discount: { type: "PERCENT", value: 5 } },
  { customer: null, lines: [["BK-005", 4]] },
  { customer: 1, lines: [["BK-003", 2], ["BK-006", 1], ["BK-008", 2]] },
  { customer: null, lines: [["BK-010", 6, 10000]] },
  { customer: 2, lines: [["BK-009", 3]], discount: { type: "AMOUNT", value: 20000 } },
  { customer: null, lines: [["BK-001", 1], ["BK-005", 2], ["BK-007", 2]] },
  { customer: 3, lines: [["BK-004", 2], ["BK-010", 5]] },
  { customer: null, lines: [["BK-008", 3]] },
  { customer: 0, lines: [["BK-009", 3], ["BK-002", 1, 4000]], discount: { type: "PERCENT", value: 10 } },
  { customer: null, lines: [["BK-006", 2], ["BK-007", 4]] },
  { customer: 1, lines: [["BK-003", 3], ["BK-004", 1]] },
  { customer: null, lines: [["BK-010", 5], ["BK-001", 2]] },
  { customer: 2, lines: [["BK-009", 2, 15000], ["BK-005", 2]] },
  { customer: null, lines: [["BK-002", 2], ["BK-008", 1]] },
];

async function login(session, identifier, password) {
  return session.post("/api/auth/login", { identifier, password });
}

async function tryLogin(session, identifier, password) {
  try {
    return await login(session, identifier, password);
  } catch (error) {
    if (error instanceof ApiError && (error.status === 401 || error.status === 403)) return null;
    throw error;
  }
}

/** Register + approve the demo tenant unless the owner can already sign in. */
async function ensureTenant(baseUrl, admin) {
  const owner = new Session(baseUrl, "owner");
  if (await tryLogin(owner, DEMO.owner.email, DEMO.owner.password)) {
    ok(`Chủ hộ ${DEMO.owner.email} đã đăng nhập được, giữ nguyên tenant`);
    return owner;
  }
  const registered = await owner.post("/api/auth/register", {
    ...DEMO.tenant,
    fullName: DEMO.owner.fullName,
    phone: DEMO.owner.phone,
    email: DEMO.owner.email,
    password: DEMO.owner.password,
    confirmPassword: DEMO.owner.password,
  }, { expect: [200, 201] });
  ok(`Đăng ký hộ kinh doanh ${registered.businessName} (${registered.status})`);
  await admin.post(`/api/auth/admin/tenants/${registered.tenantId}/approve`, {});
  ok("Admin đã phê duyệt");
  assert(await tryLogin(owner, DEMO.owner.email, DEMO.owner.password), "Chủ hộ đăng nhập sau khi duyệt");
  return owner;
}

/** Create missing staff; take each through first login, password change and PIN setup. */
async function ensureStaff(baseUrl, owner) {
  const existing = await owner.get("/api/auth/staff");
  const byEmail = new Map(existing.map((s) => [s.email, s]));
  for (const person of DEMO.staff) {
    const session = new Session(baseUrl, person.role);
    if (await tryLogin(session, person.email, person.password)) {
      ok(`${person.role} ${person.email} đã sẵn sàng`);
      continue;
    }
    if (!byEmail.has(person.email)) {
      await owner.post("/api/auth/staff", {
        fullName: person.fullName,
        email: person.email,
        phone: person.phone,
        roleCode: person.role,
        temporaryPassword: DEMO.temporaryPassword,
      }, { expect: [200, 201] });
      ok(`Tạo ${person.role} ${person.fullName}`);
    }
    const first = await login(session, person.email, DEMO.temporaryPassword);
    if (first.user.mustChangePassword) {
      await session.post("/api/auth/password/change", {
        currentPassword: DEMO.temporaryPassword,
        newPassword: person.password,
        confirmNewPassword: person.password,
      });
      ok(`${person.email} đổi mật khẩu lần đầu`);
      await login(session, person.email, person.password);
    }
    const me = await session.get("/api/auth/me");
    if (me.mustSetupPin) {
      await session.post("/api/auth/pin/setup", { pin: person.pin, confirmPin: person.pin });
      ok(`${person.email} thiết lập PIN`);
    }
  }
}

async function ensureCatalog(owner) {
  const categories = new Map(rows(await owner.get("/api/categories")).map((c) => [c.categoryName, c]));
  for (const name of DEMO.categories) {
    if (categories.has(name)) continue;
    const created = await owner.post("/api/categories", { categoryName: name },
      { headers: { "Idempotency-Key": `seed-demo:category:${encodeURIComponent(name)}` }, expect: [200, 201] });
    categories.set(name, created);
    ok(`Danh mục ${name}`);
  }
  const page = await owner.get("/api/products?size=100"); // 100 is the page-size cap
  const products = new Map(rows(page).map((p) => [p.sku, p]));
  const fresh = new Set();
  for (const [sku, barcode, productName, category, unitCode, sellingPrice, opening] of PRODUCTS) {
    if (products.has(sku)) continue;
    // initialQuantity is the opening stock: product-service forwards it to inventory as the product's first balance.
    const product = await owner.post("/api/products", {
      sku,
      barcode,
      productName,
      categoryId: categories.get(category).categoryId,
      unitCode,
      sellingPrice,
      initialQuantity: opening,
    }, { headers: { "Idempotency-Key": `seed-demo:product:${sku}` }, expect: [200, 201] });
    products.set(sku, product);
    fresh.add(sku);
  }
  ok(`${fresh.size} sản phẩm mới, ${products.size} sản phẩm tổng cộng`);
  return { products, fresh };
}

async function ensureStock(owner, { products, fresh }) {
  let thresholds = 0;
  for (const [sku, , , , , , opening, minimum] of PRODUCTS) {
    const product = products.get(sku);
    // Opening stock of a new product arrives asynchronously; wait for it instead of posting a second stock-in.
    const balance = await waitFor(`tồn đầu kỳ của ${sku}`, async () => {
      const view = await owner.get(`/api/inventory/balances/${product.productId}`);
      return view.balanceInitialized && (!fresh.has(sku) || Number(view.onHandQuantity) >= opening) ? view : null;
    }, { timeoutMs: 60_000, intervalMs: 1_000 });
    if (Number(balance.minimumQuantity ?? -1) !== minimum) {
      await owner.put(`/api/inventory/balances/${product.productId}/threshold`, { minimumQuantity: minimum },
        { headers: { "Idempotency-Key": `seed-demo:threshold:${sku}:${minimum}` } });
      thresholds += 1;
    }
  }
  ok(`${fresh.size} sản phẩm mới có tồn đầu kỳ, ${thresholds} ngưỡng cảnh báo đã đặt`);
}

async function ensureCustomers(owner) {
  let created = 0;
  for (const person of DEMO.customers) {
    if (rows(await owner.get(`/api/customers?phone=${person.phone}`)).length) continue;
    await owner.post("/api/customers", { ...person, email: person.email || undefined, address: person.address || undefined }, { expect: [200, 201] });
    created += 1;
  }
  ok(`${created} khách hàng mới, ${DEMO.customers.length} khách hàng demo`);
}

/** Cash received: the total rounded up to the next 10.000đ, so most receipts show change. */
const cashFor = (total) => Math.ceil((total + 1) / 10000) * 10000;

async function ensureOrders(baseUrl, owner, { products }) {
  const cashierInfo = DEMO.staff.find((person) => person.role === "SALES_STAFF");
  const cashier = new Session(baseUrl, "cashier");
  await login(cashier, cashierInfo.email, cashierInfo.password);
  const customerIds = [];
  for (const person of DEMO.customers) {
    customerIds.push(rows(await owner.get(`/api/customers?phone=${person.phone}`))[0]?.customerId ?? null);
  }
  const today = todayIn();
  let created = 0;
  let todaySales = 0;
  for (const [index, spec] of ORDERS.entries()) {
    const no = String(index + 1).padStart(2, "0");
    const { orderId } = await cashier.post("/api/orders", undefined,
      { headers: { "Idempotency-Key": `seed-demo:order:${no}` }, expect: [200, 201] });
    const path = `/api/orders/${orderId}`;
    let order = await cashier.get(path);
    if (order.status === "DRAFT") {
      const current = new Map(order.items.map((item) => [item.productId, Number(item.quantity)]));
      for (const [sku, quantity] of spec.lines) {
        const { productId } = products.get(sku);
        if (!current.has(productId)) await cashier.post(`${path}/items`, { productId, quantity });
        else if (current.get(productId) !== quantity) await cashier.patch(`${path}/items/${productId}`, { quantity });
      }
      for (const [sku, , amount] of spec.lines) {
        if (amount) await owner.put(`${path}/items/${products.get(sku).productId}/discount`, { amount });
      }
      if (spec.discount) await owner.put(`${path}/discount`, spec.discount, { expect: 204 });
      const customerId = spec.customer === null ? null : customerIds[spec.customer];
      if (customerId) await cashier.put(`${path}/customer`, { customerId });
      await cashier.post(`${path}/confirm`, undefined, { expect: 204 });
      order = await cashier.get(path);
    }
    if (order.status === "AWAITING_PAYMENT") {
      await cashier.post(`${path}/payments/cash`, { cashReceived: cashFor(Number(order.totalAmount)) },
        { headers: { "Idempotency-Key": `seed-demo:cash:${no}` }, expect: 204 });
      created += 1;
    }
    order = await waitFor(`đơn ${order.orderNumber} hoàn tất`, async () => {
      const view = await cashier.get(path);
      return ["DRAFT", "AWAITING_PAYMENT", "PAID_PENDING_STOCK"].includes(view.status) ? null : view;
    }, { timeoutMs: 60_000, intervalMs: 1_000 });
    assert(order.status === "COMPLETED", `đơn ${order.orderNumber} ở trạng thái ${order.status}`);
    const receipt = await cashier.get(`${path}/receipt`);
    const completedOn = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Ho_Chi_Minh" }).format(new Date(receipt.completedAt));
    if (completedOn === today) todaySales += Number(order.totalAmount);
  }
  ok(`${created} đơn tiền mặt mới, ${ORDERS.length} đơn demo đã hoàn tất`);
  if (todaySales > 0) {
    // Report pulls OrderCompleted from order-service on a schedule; wait until today's figure includes the seed.
    const report = await waitFor("báo cáo doanh thu nhận các đơn demo", async () => {
      const view = await owner.get(`/api/reports/revenue?from=${today}&to=${today}&groupBy=day`);
      return Number(view.totals.salesAmount) >= todaySales ? view : null;
    }, { timeoutMs: 120_000, intervalMs: 3_000 });
    ok(`Báo cáo hôm nay: ${report.totals.completedOrderCount} đơn, doanh thu bán ${report.totals.salesAmount}đ`);
  }
}

run(async () => {
  const { baseUrl, adminPassword, adminEmail } = readOptions();
  console.log(`Seed demo RagPOS qua ${baseUrl}`);

  step("Admin hệ thống đăng nhập");
  const admin = new Session(baseUrl, "admin");
  await login(admin, adminEmail, adminPassword);
  ok(adminEmail);

  step("Hộ kinh doanh demo và Chủ hộ");
  const owner = await ensureTenant(baseUrl, admin);

  step("Nhân sự: Quản lý, Thu ngân, Nhân viên kho");
  await ensureStaff(baseUrl, owner);

  step("Danh mục và sản phẩm");
  const catalog = await ensureCatalog(owner);

  step("Tồn kho đầu kỳ và ngưỡng cảnh báo");
  await ensureStock(owner, catalog);

  step("Khách hàng thân thiết");
  await ensureCustomers(owner);

  step("Đơn bán tiền mặt (Thu ngân), có giảm giá dòng và giảm hóa đơn");
  await ensureOrders(baseUrl, owner, catalog);

  console.log("\nTài khoản demo:");
  console.log(`  Chủ hộ         ${DEMO.owner.email} / ${DEMO.owner.password}`);
  for (const person of DEMO.staff) {
    console.log(`  ${person.role.padEnd(16)}${person.email} / ${person.password} (PIN ${person.pin})`);
  }
});
