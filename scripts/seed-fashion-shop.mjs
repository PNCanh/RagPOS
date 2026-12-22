#!/usr/bin/env node
// Clothing shop for load/report testing, created through the public API (same rules as the app).
// Idempotent: rerun leaves the existing tenant, staff, categories and products alone.
//
//   node scripts/seed-fashion-shop.mjs [--base-url http://localhost:8080] [--env-file .env] [--accounts-file TestAccount.md]
//
// Result: tenant "Thời trang An Nhiên" (ACTIVE) with Chủ hộ, Quản lý, 2 Thu ngân, Nhân viên kho; 4 categories;
// 20 clothing products (unit cai) with opening stock well above 1000 so a year of orders
// (scripts/seed-fashion-orders.mjs) never runs out. Writes the accounts to --accounts-file.
import { writeFileSync } from "node:fs";
import { ApiError, Session, assert, ok, readOptions, rows, run, step, waitFor } from "./lib/ragpos-client.mjs";
import { PRODUCTS, SHOP } from "./lib/fashion-shop.mjs";

const CATEGORIES = [...new Set(PRODUCTS.map((p) => p[3]))];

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

async function ensureTenant(baseUrl, admin) {
  const owner = new Session(baseUrl, "owner");
  if (await tryLogin(owner, SHOP.owner.email, SHOP.owner.password)) {
    ok(`Chủ hộ ${SHOP.owner.email} đã đăng nhập được, giữ nguyên tenant`);
    return owner;
  }
  const registered = await owner.post("/api/auth/register", {
    ...SHOP.tenant,
    fullName: SHOP.owner.fullName,
    phone: SHOP.owner.phone,
    email: SHOP.owner.email,
    password: SHOP.owner.password,
    confirmPassword: SHOP.owner.password,
  }, { expect: [200, 201] });
  ok(`Đăng ký hộ kinh doanh ${registered.businessName} (${registered.status})`);
  await admin.post(`/api/auth/admin/tenants/${registered.tenantId}/approve`, {});
  ok("Admin đã phê duyệt");
  assert(await tryLogin(owner, SHOP.owner.email, SHOP.owner.password), "Chủ hộ đăng nhập sau khi duyệt");
  return owner;
}

async function ensureStaff(baseUrl, owner) {
  const byEmail = new Map((await owner.get("/api/auth/staff")).map((s) => [s.email, s]));
  for (const person of SHOP.staff) {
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
        temporaryPassword: SHOP.temporaryPassword,
      }, { expect: [200, 201] });
      ok(`Tạo ${person.role} ${person.fullName}`);
    }
    const first = await login(session, person.email, SHOP.temporaryPassword);
    if (first.user.mustChangePassword) {
      await session.post("/api/auth/password/change", {
        currentPassword: SHOP.temporaryPassword,
        newPassword: person.password,
        confirmNewPassword: person.password,
      });
      await login(session, person.email, person.password);
    }
    const me = await session.get("/api/auth/me");
    if (me.mustSetupPin) await session.post("/api/auth/pin/setup", { pin: person.pin, confirmPin: person.pin });
    ok(`${person.email} đổi mật khẩu lần đầu và đặt PIN`);
  }
}

async function ensureCatalog(owner) {
  const categories = new Map(rows(await owner.get("/api/categories")).map((c) => [c.categoryName, c]));
  for (const name of CATEGORIES) {
    if (categories.has(name)) continue;
    categories.set(name, await owner.post("/api/categories", { categoryName: name },
      { headers: { "Idempotency-Key": `seed-fashion:category:${encodeURIComponent(name)}` }, expect: [200, 201] }));
    ok(`Danh mục ${name}`);
  }
  const products = new Map(rows(await owner.get("/api/products?size=100")).map((p) => [p.sku, p]));
  const fresh = new Set();
  for (const [sku, barcode, productName, category, sellingPrice, opening] of PRODUCTS) {
    if (products.has(sku)) continue;
    products.set(sku, await owner.post("/api/products", {
      sku, barcode, productName, categoryId: categories.get(category).categoryId, unitCode: "cai", sellingPrice, initialQuantity: opening,
    }, { headers: { "Idempotency-Key": `seed-fashion:product:${sku}` }, expect: [200, 201] }));
    fresh.add(sku);
  }
  ok(`${fresh.size} sản phẩm mới, ${products.size} sản phẩm tổng cộng`);

  let thresholds = 0;
  for (const [sku, , , , , opening, minimum] of PRODUCTS) {
    const { productId } = products.get(sku);
    const balance = await waitFor(`tồn đầu kỳ của ${sku}`, async () => {
      const view = await owner.get(`/api/inventory/balances/${productId}`);
      return view.balanceInitialized && (!fresh.has(sku) || Number(view.onHandQuantity) >= opening) ? view : null;
    }, { timeoutMs: 60_000, intervalMs: 1_000 });
    if (Number(balance.minimumQuantity ?? -1) !== minimum) {
      await owner.put(`/api/inventory/balances/${productId}/threshold`, { minimumQuantity: minimum },
        { headers: { "Idempotency-Key": `seed-fashion:threshold:${sku}:${minimum}` } });
      thresholds += 1;
    }
  }
  ok(`Tồn đầu kỳ đã vào kho, ${thresholds} ngưỡng cảnh báo đã đặt`);
}

function writeAccounts(file, baseUrl) {
  const lines = [
    `# Tài khoản test: ${SHOP.tenant.businessName}`,
    "",
    `Tạo bằng \`node scripts/seed-fashion-shop.mjs\` trên stack local (web http://localhost:3000, gateway ${baseUrl}).`,
    "",
    `- Hộ kinh doanh: **${SHOP.tenant.businessName}** · MST ${SHOP.tenant.taxCode} · ${SHOP.tenant.address}`,
    "- Trạng thái: ACTIVE (Admin đã phê duyệt)",
    "",
    "| Vai trò | Họ tên | Email (đăng nhập) | Số điện thoại | Mật khẩu | PIN |",
    "|---|---|---|---|---|---|",
    `| Chủ hộ (OWNER) | ${SHOP.owner.fullName} | ${SHOP.owner.email} | ${SHOP.owner.phone} | ${SHOP.owner.password} | (không có) |`,
    ...SHOP.staff.map((p) => `| ${p.role} | ${p.fullName} | ${p.email} | ${p.phone} | ${p.password} | ${p.pin} |`),
    "",
    `Mật khẩu tạm lúc tạo nhân viên là \`${SHOP.temporaryPassword}\`; script đã đăng nhập lần đầu, đổi sang mật khẩu ở bảng trên và đặt PIN.`,
    "",
    "## Sản phẩm (đơn vị: cái)",
    "",
    "| SKU | Tên | Danh mục | Giá bán | Tồn đầu kỳ | Ngưỡng cảnh báo |",
    "|---|---|---|---:|---:|---:|",
    ...PRODUCTS.map(([sku, , name, cat, price, opening, min]) =>
      `| ${sku} | ${name} | ${cat} | ${price.toLocaleString("vi-VN")}đ | ${opening.toLocaleString("vi-VN")} | ${min} |`),
    "",
  ];
  writeFileSync(file, lines.join("\n"), "utf8");
  ok(`Đã ghi ${file}`);
}

run(async () => {
  const { baseUrl, adminPassword, adminEmail, values } = readOptions({ "accounts-file": { type: "string" } });
  const accountsFile = values["accounts-file"] ?? "TestAccount.md";
  console.log(`Seed shop thời trang qua ${baseUrl}`);

  step("Admin hệ thống đăng nhập");
  const admin = new Session(baseUrl, "admin");
  await login(admin, adminEmail, adminPassword);
  ok(adminEmail);

  step("Hộ kinh doanh và Chủ hộ");
  const owner = await ensureTenant(baseUrl, admin);

  step("Nhân sự: Quản lý, 2 Thu ngân, Nhân viên kho");
  await ensureStaff(baseUrl, owner);

  step("Danh mục, 20 sản phẩm, tồn đầu kỳ");
  await ensureCatalog(owner);

  step("Ghi danh sách tài khoản");
  writeAccounts(accountsFile, baseUrl);
});
