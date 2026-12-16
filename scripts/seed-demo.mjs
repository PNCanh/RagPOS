#!/usr/bin/env node
// Demo data for a local RagPOS stack, created through the public API so every rule of the services applies.
// Idempotent: run it again and existing tenant, staff, categories, products and stock are left alone.
//
//   node scripts/seed-demo.mjs [--base-url http://localhost:8080] [--env-file .env.local-db] [--admin-password ...]
//
// Result: tenant "Tạp hóa Hoa Mai" (ACTIVE) with Chủ hộ, Quản lý, Thu ngân and Nhân viên kho (passwords below, PIN
// for the three staff), 5 categories, 30 products with opening stock and low-stock thresholds, 4 customers.
// Not seeded: the discount policy (this backend has none; line discounts are set per order by the Owner).
import { ApiError, Session, assert, ok, readOptions, rows, run, step, waitFor } from "./lib/ragpos-client.mjs";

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
  categories: ["Đồ uống", "Bánh kẹo", "Gia vị", "Đồ gia dụng", "Vệ sinh cá nhân"],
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
  ["DU-001", "8934588012345", "Nước suối Lavie 500ml", "Đồ uống", "chai", 6000, 120, 24],
  ["DU-002", "8934588023456", "Coca-Cola lon 330ml", "Đồ uống", "lon", 10000, 96, 24],
  ["DU-003", "8934588034567", "Trà xanh Không Độ 455ml", "Đồ uống", "chai", 10000, 48, 12],
  ["DU-004", "8934588045678", "Sữa tươi Vinamilk 1L", "Đồ uống", "hop", 32000, 30, 10],
  ["DU-005", "8934588056789", "Cà phê sữa Highlands lon", "Đồ uống", "lon", 15000, 40, 12],
  ["DU-006", "8934588067890", "Bia Saigon lon 330ml", "Đồ uống", "lon", 14000, 72, 24],
  ["BK-001", "8934588112345", "Bánh Oreo 133g", "Bánh kẹo", "goi", 15000, 40, 10],
  ["BK-002", "8934588123456", "Bánh gạo One One 150g", "Bánh kẹo", "goi", 18000, 36, 10],
  ["BK-003", "8934588134567", "Kẹo Alpenliebe gói 115g", "Bánh kẹo", "goi", 12000, 50, 10],
  ["BK-004", "8934588145678", "Snack Oishi 42g", "Bánh kẹo", "goi", 7000, 80, 20],
  ["BK-005", "8934588156789", "Chocopie hộp 12 cái", "Bánh kẹo", "hop", 45000, 20, 6],
  ["BK-006", "8934588167890", "Bánh mì sandwich Kinh Đô", "Bánh kẹo", "goi", 20000, 15, 5],
  ["GV-001", "8934588212345", "Nước mắm Nam Ngư 900ml", "Gia vị", "chai", 42000, 24, 6],
  ["GV-002", "8934588223456", "Dầu ăn Tường An 1L", "Gia vị", "chai", 52000, 24, 6],
  ["GV-003", "8934588234567", "Hạt nêm Knorr 400g", "Gia vị", "goi", 28000, 30, 8],
  ["GV-004", "8934588245678", "Đường Biên Hòa 1kg", "Gia vị", "kg", 24000, 50, 10],
  ["GV-005", "8934588256789", "Gạo ST25 (cân)", "Gia vị", "kg", 32000, 150, 30],
  ["GV-006", "8934588267890", "Muối i-ốt 500g", "Gia vị", "goi", 6000, 40, 10],
  ["GD-001", "8934588312345", "Nước rửa chén Sunlight 750g", "Đồ gia dụng", "chai", 35000, 30, 8],
  ["GD-002", "8934588323456", "Bột giặt OMO 3kg", "Đồ gia dụng", "tui", 145000, 12, 4],
  ["GD-003", "8934588334567", "Túi rác cuộn 3 cuộn", "Đồ gia dụng", "bo", 25000, 30, 8],
  ["GD-004", "8934588345678", "Pin Panasonic AA vỉ 4", "Đồ gia dụng", "bo", 28000, 25, 6],
  ["GD-005", "8934588356789", "Bóng đèn LED 9W", "Đồ gia dụng", "cai", 45000, 18, 5],
  ["GD-006", "8934588367890", "Giấy vệ sinh Pulppy lốc 10", "Đồ gia dụng", "bo", 55000, 20, 6],
  ["VS-001", "8934588412345", "Dầu gội Clear 650g", "Vệ sinh cá nhân", "chai", 125000, 15, 4],
  ["VS-002", "8934588423456", "Sữa tắm Lifebuoy 850g", "Vệ sinh cá nhân", "chai", 110000, 15, 4],
  ["VS-003", "8934588434567", "Kem đánh răng P/S 180g", "Vệ sinh cá nhân", "cai", 32000, 30, 8],
  ["VS-004", "8934588445678", "Bàn chải Colgate", "Vệ sinh cá nhân", "cai", 15000, 40, 10],
  ["VS-005", "8934588456789", "Xà bông Lifebuoy 90g", "Vệ sinh cá nhân", "cai", 9000, 60, 12],
  ["VS-006", "8934588467890", "Khăn giấy Tempo gói 10", "Vệ sinh cá nhân", "goi", 12000, 50, 10],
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
      { headers: { "Idempotency-Key": `seed-demo:category:${DEMO.categories.indexOf(name)}` }, expect: [200, 201] });
    categories.set(name, created);
    ok(`Danh mục ${name}`);
  }
  const page = await owner.get("/api/products?size=100"); // 100 is the page-size cap; the demo set is 30 rows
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

  console.log("\nTài khoản demo:");
  console.log(`  Chủ hộ         ${DEMO.owner.email} / ${DEMO.owner.password}`);
  for (const person of DEMO.staff) {
    console.log(`  ${person.role.padEnd(16)}${person.email} / ${person.password} (PIN ${person.pin})`);
  }
});
