#!/usr/bin/env node
// Dedicated Auth & Gateway Edge Security end-to-end verification through api-gateway.
//
//   node scripts/e2e-auth-security.mjs [--base-url http://localhost:8080] [--env-file .env.local-db] [--admin-password ...]
//
// Node 20+, zero extra packages. Covers 6 security groups:
//   1. Gateway Edge Security (/internal/** block, CSRF Origin Guard with cookie-only requests, spoofed header stripping)
//   2. Multi-tenant Isolation (Tenant A vs Tenant B across auth, customers, products, orders, tenant audit logs)
//   3. Privilege Escalation Prevention (MANAGER hierarchy, DENY precedence, ALLOW audit.view.tenant, SYSTEM_ADMIN boundaries)
//   4. Onboarding Guard (mustChangePassword -> 403 PASSWORD_CHANGE_REQUIRED, mustSetupPin -> 403 PIN_SETUP_REQUIRED)
//   5. Brute-Force Lockout (Password & Quick PIN 5-failure lockout -> 403, Owner unlock / reset-pin)
//   6. Instant Session Revocation (BR-FR01-06 on staff lock, tenant lock, password change) & UC04 / Password History
import { ApiError, Session, assert, ok, readOptions, rows, run, step } from "./lib/ragpos-client.mjs";

const stamp = Date.now().toString().slice(-8);
const randDigits = () => String(Math.floor(10_000_000 + Math.random() * 89_999_999));
const TEMP_PASSWORD = "Temp@12345";

const TENANT_A = {
  businessName: `AuthSec A ${stamp}`,
  taxCode: `91${randDigits()}`,
  address: "10 Đường Bảo Mật A, Thủ Đức, TP. HCM",
};
const OWNER_A = {
  fullName: "Chủ hộ Sec A",
  email: `owner.a.${stamp}@sec.example.com`,
  phone: `09${randDigits()}`,
  password: "OwnerA@12345",
};

const TENANT_B = {
  businessName: `AuthSec B ${stamp}`,
  taxCode: `92${randDigits()}`,
  address: "20 Đường Bảo Mật B, Quận 1, TP. HCM",
};
const OWNER_B = {
  fullName: "Chủ hộ Sec B",
  email: `owner.b.${stamp}@sec.example.com`,
  phone: `09${randDigits()}`,
  password: "OwnerB@12345",
};

const makeStaff = (label, role, password, pin) => ({
  fullName: `${label} ${stamp}`,
  email: `${label.toLowerCase().replace(/\s+/g, ".")}.${stamp}@sec.example.com`,
  phone: `08${randDigits()}`,
  role,
  password,
  pin,
});

const key = (name) => `authsec:${stamp}:${name}`;
const idem = (name) => ({ "Idempotency-Key": key(name) });

function errorCodeOf(body) {
  return body && typeof body === "object" ? (body.code ?? body.errorCode) : undefined;
}

async function expectError(promise, status, label, expectedCode) {
  try {
    await promise;
  } catch (error) {
    if (error instanceof ApiError && [].concat(status).includes(error.status)) {
      if (expectedCode) {
        const actual = error.errorCode;
        assert(
          [].concat(expectedCode).includes(actual),
          `${label}: mong đợi mã lỗi ${expectedCode}, thực tế ${actual ?? "(none)"} (HTTP ${error.status})`
        );
      }
      ok(`${label} → ${error.status}${error.errorCode ? " " + error.errorCode : ""}`);
      return error;
    }
    throw error;
  }
  throw new Error(`Kiểm tra thất bại: ${label} phải bị từ chối với HTTP ${status}`);
}

/**
 * Cookie-only HTTP request WITHOUT Authorization Bearer header so api-gateway CsrfOriginGuardFilter is exercised
 * exactly as a browser would behave.
 */
async function cookieOnlyRequest(session, method, path, { body, headers = {}, expect } = {}) {
  const reqHeaders = { Accept: "application/json", ...headers };
  if (session.cookies.size) {
    reqHeaders.Cookie = [...session.cookies].map(([k, v]) => `${k}=${v}`).join("; ");
  }
  const init = { method, headers: reqHeaders };
  if (body !== undefined) {
    init.headers["Content-Type"] = "application/json; charset=utf-8";
    init.body = JSON.stringify(body);
  }
  const response = await fetch(session.baseUrl + path, init);
  const text = await response.text();
  let data;
  try {
    data = text ? JSON.parse(text) : undefined;
  } catch {
    data = text;
  }
  const allowed = expect === undefined ? response.ok : [].concat(expect).includes(response.status);
  if (!allowed) throw new ApiError(method, path, response.status, data);
  return { status: response.status, data, code: errorCodeOf(data) };
}

const login = (session, identifier, password) => session.post("/api/auth/login", { identifier, password });

async function createAndApproveTenant(baseUrl, admin, tenantInfo, ownerInfo) {
  const owner = new Session(baseUrl, ownerInfo.fullName);
  const registered = await owner.post("/api/auth/register", {
    ...tenantInfo,
    ...ownerInfo,
    confirmPassword: ownerInfo.password,
  }, { expect: [200, 201] });
  assert(registered.status === "PENDING", `tenant ${tenantInfo.businessName} mới ở trạng thái PENDING`);
  const approved = await admin.post(`/api/auth/admin/tenants/${registered.tenantId}/approve`, {});
  assert(approved.status === "ACTIVE", `tenant ${tenantInfo.businessName} ACTIVE sau khi duyệt`);
  const ownerLogin = await login(owner, ownerInfo.email, ownerInfo.password);
  assert(ownerLogin.user.role === "OWNER", "Chủ hộ đăng nhập được");
  return { tenantId: registered.tenantId, owner, ownerId: ownerLogin.user.userId };
}

async function createRawStaff(owner, person) {
  return owner.post("/api/auth/staff", {
    fullName: person.fullName,
    email: person.email,
    phone: person.phone,
    roleCode: person.role,
    temporaryPassword: TEMP_PASSWORD,
  }, { expect: [200, 201] });
}

async function onboardStaff(baseUrl, owner, person, { verifyGuards = false } = {}) {
  const created = await createRawStaff(owner, person);
  assert(created.mustChangePassword === true, `${person.role} mới tạo phải bật mustChangePassword`);
  const session = new Session(baseUrl, person.fullName);
  const first = await login(session, person.email, TEMP_PASSWORD);
  assert(first.user.mustChangePassword === true, "đăng nhập lần đầu yêu cầu đổi mật khẩu");

  if (verifyGuards) {
    const meBefore = await session.get("/api/auth/me");
    assert(meBefore.mustChangePassword === true, "GET /api/auth/me vẫn chạy khi chưa đổi mật khẩu");
    await expectError(session.get("/api/auth/staff"), 403, "Chặn /api/auth/staff khi chưa đổi MK", "PASSWORD_CHANGE_REQUIRED");
    await expectError(session.get("/api/customers"), 403, "Chặn /api/customers khi chưa đổi MK", "PASSWORD_CHANGE_REQUIRED");
  }

  await session.post("/api/auth/password/change", {
    currentPassword: TEMP_PASSWORD,
    newPassword: person.password,
    confirmNewPassword: person.password,
  });

  await login(session, person.email, person.password);
  const meAfterPwd = await session.get("/api/auth/me");
  assert(meAfterPwd.mustSetupPin === true, "sau đổi mật khẩu phải thiết lập PIN");

  if (verifyGuards) {
    await expectError(session.get("/api/auth/staff"), 403, "Chặn /api/auth/staff khi chưa cài PIN", "PIN_SETUP_REQUIRED");
    await expectError(session.get("/api/customers"), 403, "Chặn /api/customers khi chưa cài PIN", "PIN_SETUP_REQUIRED");
  }

  await session.post("/api/auth/pin/setup", { pin: person.pin, confirmPin: person.pin });

  if (verifyGuards) {
    const customers = await session.get("/api/customers");
    assert(customers !== undefined, "Sau khi cài PIN gọi /api/customers thành công 200");
    ok("Sau khi hoàn tất đổi MK + cài PIN gọi /api/customers thành công");
  }

  return { session, userId: created.userId, person };
}

run(async () => {
  const { baseUrl, adminPassword, adminEmail } = readOptions();
  console.log(`E2E Auth Security RagPOS qua ${baseUrl} (stamp ${stamp})`);

  const today = new Date();
  const day = (offset) => new Date(today.getTime() + offset * 86_400_000).toISOString().slice(0, 10);
  const reportWindow = `from=${day(-1)}&to=${day(1)}`;

  const admin = new Session(baseUrl, "SYSTEM_ADMIN");
  await login(admin, adminEmail, adminPassword);
  ok("SYSTEM_ADMIN đăng nhập thành công");

  step("Chuẩn bị 2 tenant độc lập (A và B)");
  const tenantA = await createAndApproveTenant(baseUrl, admin, TENANT_A, OWNER_A);
  const tenantB = await createAndApproveTenant(baseUrl, admin, TENANT_B, OWNER_B);
  ok(`Tenant A=${tenantA.tenantId}, Tenant B=${tenantB.tenantId}`);

  step("1. Gateway Edge Security (/internal/**, CSRF Origin Guard, Header Strip)");
  const anon = new Session(baseUrl, "anon");
  await expectError(
    anon.post("/internal/auth/verify-session", {}),
    404,
    "Chặn POST /internal/auth/verify-session qua Gateway",
    "NOT_FOUND"
  );
  await expectError(
    anon.post("/internal;x=1/auth/verify-session", {}),
    404,
    "Chặn bypass matrix param POST /internal;x=1/auth/verify-session",
    "NOT_FOUND"
  );

  // Cookie-only CSRF Origin Guard checks (no Authorization header)
  const evilOriginRes = await cookieOnlyRequest(tenantA.owner, "POST", "/api/customers", {
    body: { fullName: "CSRF Evil" },
    headers: { Origin: "https://evil.example" },
    expect: 403,
  });
  assert(evilOriginRes.code === "CSRF_ORIGIN_REJECTED", `Origin evil phải trả CSRF_ORIGIN_REJECTED, thực tế ${evilOriginRes.code}`);
  ok("Cookie-only Origin: https://evil.example → 403 CSRF_ORIGIN_REJECTED");

  const crossSiteRes = await cookieOnlyRequest(tenantA.owner, "POST", "/api/customers", {
    body: { fullName: "CSRF CrossSite" },
    headers: { "Sec-Fetch-Site": "cross-site" },
    expect: 403,
  });
  assert(crossSiteRes.code === "CSRF_ORIGIN_REJECTED", `Sec-Fetch-Site: cross-site phải trả CSRF_ORIGIN_REJECTED, thực tế ${crossSiteRes.code}`);
  ok("Cookie-only Sec-Fetch-Site: cross-site → 403 CSRF_ORIGIN_REJECTED");

  const allowedOriginRes = await cookieOnlyRequest(tenantA.owner, "POST", "/api/customers", {
    body: { fullName: `CSRF Allowed ${stamp}`, phone: `09${randDigits()}` },
    headers: { Origin: "http://localhost:3000" },
    expect: [200, 201],
  });
  assert(allowedOriginRes.data?.customerId, "Cookie-only Origin: http://localhost:3000 phải được cho qua");
  ok("Cookie-only Origin: http://localhost:3000 → 201 (cho qua CSRF Guard)");

  // Spoofed internal/identity headers must be stripped by Gateway
  const spoofHeaders = {
    "X-Tenant-Id": tenantB.tenantId,
    "X-User-Id": tenantB.ownerId,
    "X-User-Role": "SYSTEM_ADMIN",
    "X-Internal-Secret": "fake-secret",
    "X-Internal-Token": "fake-token",
    "X-Source-Service": "spoofed-service",
  };
  await expectError(
    tenantA.owner.get("/api/auth/admin/tenants", { headers: spoofHeaders }),
    403,
    "Giả mạo X-User-Role: SYSTEM_ADMIN vẫn bị 403 trên /api/auth/admin/tenants"
  );
  const customerB = await tenantB.owner.post("/api/customers", {
    fullName: `Khách Tenant B ${stamp}`,
    phone: `09${randDigits()}`,
  }, { expect: [200, 201] });
  await expectError(
    tenantA.owner.get(`/api/customers/${customerB.customerId}`, { headers: spoofHeaders }),
    404,
    "Giả mạo X-Tenant-Id Tenant B kèm session Tenant A vẫn không đọc được khách Tenant B"
  );

  step("2. Multi-tenant Isolation (Tenant A vs Tenant B)");
  const customerA = await tenantA.owner.post("/api/customers", {
    fullName: `Khách Tenant A ${stamp}`,
    phone: `09${randDigits()}`,
  }, { expect: [200, 201] });
  const categoryA = await tenantA.owner.post("/api/categories", { categoryName: `DM A ${stamp}` }, { headers: idem("cat:a"), expect: [200, 201] });
  const productA = await tenantA.owner.post("/api/products", {
    sku: `SEC-A-${stamp}`,
    barcode: `893${randDigits()}`,
    productName: `SP Tenant A ${stamp}`,
    categoryId: categoryA.categoryId,
    unitCode: "lon",
    sellingPrice: 12000,
  }, { headers: idem("prod:a"), expect: [200, 201] });
  const orderA = await tenantA.owner.post("/api/orders", undefined, { headers: idem("ord:a"), expect: [200, 201] });

  await expectError(tenantB.owner.get(`/api/customers/${customerA.customerId}`), 404, "Owner B đọc customer của A");
  await expectError(tenantB.owner.get(`/api/products/${productA.productId}`), 404, "Owner B đọc product của A");
  await expectError(tenantB.owner.get(`/api/orders/${orderA.orderId}`), 404, "Owner B đọc order của A");

  await expectError(
    tenantA.owner.patch(`/api/auth/staff/${tenantB.ownerId}`, { fullName: "Hack B" }),
    [403, 404],
    "Owner A sửa nhân sự của Tenant B"
  );
  await expectError(
    tenantA.owner.post(`/api/auth/staff/${tenantB.ownerId}/lock`, {}),
    [403, 404],
    "Owner A khóa nhân sự của Tenant B"
  );
  await expectError(
    tenantA.owner.get(`/api/auth/staff/${tenantB.ownerId}/permissions`),
    [403, 404],
    "Owner A xem quyền nhân sự của Tenant B"
  );
  const auditForA = await tenantA.owner.get(`/api/auth/staff/audit-logs?tenantId=${tenantB.tenantId}&size=50`);
  const auditItemsA = rows(auditForA);
  assert(auditItemsA.length > 0, "Tenant A phải có bản ghi audit log");
  assert(
    auditItemsA.every((entry) => entry.tenantId === tenantA.tenantId),
    "GET /api/auth/staff/audit-logs?tenantId=<B> chỉ được trả log của Tenant A"
  );
  ok(`Tenant A audit-logs cô lập hoàn toàn (${auditItemsA.length} dòng đều thuộc Tenant A)`);

  step("3. Onboarding Guard (mustChangePassword & mustSetupPin)");
  const managerA1 = await onboardStaff(
    baseUrl,
    tenantA.owner,
    makeStaff("Manager A1", "MANAGER", "Manager1@12345", "112233"),
    { verifyGuards: true }
  );

  step("4. Privilege Escalation Prevention (Hierarchy, ALLOW/DENY, SYSTEM_ADMIN)");
  const managerA2 = await onboardStaff(
    baseUrl,
    tenantA.owner,
    makeStaff("Manager A2", "MANAGER", "Manager2@12345", "223344")
  );
  const salesA = await onboardStaff(
    baseUrl,
    tenantA.owner,
    makeStaff("Sales A", "SALES_STAFF", "SalesA@12345", "334455")
  );

  for (const [label, targetId] of [["Owner A", tenantA.ownerId], ["Manager A2", managerA2.userId]]) {
    await expectError(managerA1.session.patch(`/api/auth/staff/${targetId}`, { fullName: "Escalate" }), 403, `Manager A1 PATCH ${label}`);
    await expectError(managerA1.session.post(`/api/auth/staff/${targetId}/lock`, {}), 403, `Manager A1 lock ${label}`);
    await expectError(managerA1.session.post(`/api/auth/staff/${targetId}/unlock`, {}), 403, `Manager A1 unlock ${label}`);
    await expectError(
      managerA1.session.post(`/api/auth/staff/${targetId}/reset-password`, {
        temporaryPassword: TEMP_PASSWORD,
        confirmTemporaryPassword: TEMP_PASSWORD,
      }),
      403,
      `Manager A1 reset-password ${label}`
    );
    await expectError(managerA1.session.post(`/api/auth/staff/${targetId}/reset-pin`, {}), 403, `Manager A1 reset-pin ${label}`);
    await expectError(
      managerA1.session.put(`/api/auth/staff/${targetId}/permissions`, { overrides: [] }),
      403,
      `Manager A1 PUT permissions ${label}`
    );
  }

  // Manager audit.view.tenant gate + ALLOW override + instant session revocation
  await expectError(managerA1.session.get("/api/auth/staff/audit-logs"), 403, "Manager A1 chưa có audit.view.tenant");
  await tenantA.owner.put(`/api/auth/staff/${managerA1.userId}/permissions`, {
    overrides: [{ permissionCode: "audit.view.tenant", effect: "ALLOW" }],
  });
  await expectError(
    managerA1.session.get("/api/auth/me"),
    401,
    "Phiên cũ của Manager A1 bị thu hồi ngay sau khi đổi quyền"
  );
  await login(managerA1.session, managerA1.person.email, managerA1.person.password);
  const managerAudit = await managerA1.session.get(`/api/auth/staff/audit-logs?tenantId=${tenantB.tenantId}&size=20`);
  assert(
    rows(managerAudit).every((entry) => entry.tenantId === tenantA.tenantId),
    "Manager A1 có audit.view.tenant chỉ được xem log của Tenant A"
  );
  ok("Manager A1 sau khi cấp ALLOW audit.view.tenant và đăng nhập lại → 200 (cô lập Tenant A)");

  // DENY precedence on sales.order.create
  await tenantA.owner.put(`/api/auth/staff/${salesA.userId}/permissions`, {
    overrides: [{ permissionCode: "sales.order.create", effect: "DENY" }],
  });
  await expectError(
    salesA.session.get("/api/auth/me"),
    401,
    "Phiên cũ của Sales A bị thu hồi ngay sau khi áp DENY"
  );
  await login(salesA.session, salesA.person.email, salesA.person.password);
  await expectError(
    salesA.session.post("/api/orders", undefined, { headers: idem("ord:denied") }),
    403,
    "Sales A bị áp DENY sales.order.create không tạo được đơn"
  );

  // SYSTEM_ADMIN must be blocked from tenant endpoints
  for (const [path, expectedStatus] of [
    ["/api/orders", 403],
    [`/api/reports/revenue?${reportWindow}`, 403],
    // inventory-service's AuthProfileClient rejects missing tenantId with 401 INVALID_SESSION
    ["/api/inventory/balances", [401, 403]],
    ["/api/customers", 403],
    ["/api/auth/staff", 403],
    ["/api/auth/staff/audit-logs", 403],
  ]) {
    await expectError(admin.get(path), expectedStatus, `SYSTEM_ADMIN bị chặn ${path}`);
  }

  step("5. Brute-Force Lockout (Password & Quick PIN)");
  const bruteTarget = await onboardStaff(
    baseUrl,
    tenantA.owner,
    makeStaff("Brute Staff", "SALES_STAFF", "Brute@12345", "556677")
  );
  for (let i = 1; i <= 5; i += 1) {
    await expectError(
      login(new Session(baseUrl, `pwd-fail-${i}`), bruteTarget.person.email, "WrongPwd@999"),
      [401, 403],
      `Sai mật khẩu lần ${i}/5`
    );
  }
  await expectError(
    login(new Session(baseUrl, "pwd-after-lock"), bruteTarget.person.email, bruteTarget.person.password),
    403,
    "Lần 6 đúng mật khẩu khi đã bị khóa brute-force"
  );
  await tenantA.owner.post(`/api/auth/staff/${bruteTarget.userId}/unlock`, {});
  await login(bruteTarget.session, bruteTarget.person.email, bruteTarget.person.password);
  ok("Owner mở khóa → Brute Staff đăng nhập lại thành công 200");

  for (let i = 1; i <= 5; i += 1) {
    await expectError(
      tenantA.owner.fork(`pin-fail-${i}`).post("/api/auth/login/pin", {
        tenantId: tenantA.tenantId,
        userId: bruteTarget.userId,
        pin: "000000",
      }),
      [401, 403],
      `Sai Quick PIN lần ${i}/5`
    );
  }
  await expectError(
    tenantA.owner.fork("pin-after-lock").post("/api/auth/login/pin", {
      tenantId: tenantA.tenantId,
      userId: bruteTarget.userId,
      pin: bruteTarget.person.pin,
    }),
    403,
    "Lần 6 đúng Quick PIN khi đã bị khóa PIN"
  );
  const resetPinRes = await tenantA.owner.post(`/api/auth/staff/${bruteTarget.userId}/reset-pin`, {});
  assert(resetPinRes.mustSetupPin === true, "reset-pin phải đặt mustSetupPin=true");
  ok("Owner reset-pin → mustSetupPin=true");

  step("6. Instant Session Revocation (BR-FR01-06) & UC04 Recovery / Password History");
  const activeStaff = await onboardStaff(
    baseUrl,
    tenantA.owner,
    makeStaff("Revoke Staff", "SALES_STAFF", "Revoke@12345", "667788")
  );
  await activeStaff.session.get("/api/auth/me");
  await activeStaff.session.get("/api/customers");
  await tenantA.owner.post(`/api/auth/staff/${activeStaff.userId}/lock`, {});
  await expectError(activeStaff.session.get("/api/auth/me"), 401, "Staff bị khóa → /api/auth/me 401 ngay lập tức");
  await expectError(activeStaff.session.get("/api/customers"), 401, "Staff bị khóa → /api/customers 401 ngay lập tức");

  // Tenant lock instantly revokes Owner B's active session
  await tenantB.owner.get("/api/auth/me");
  await tenantB.owner.get("/api/customers");
  await admin.post(`/api/auth/admin/tenants/${tenantB.tenantId}/lock`, {});
  await expectError(tenantB.owner.get("/api/auth/me"), 401, "Tenant B bị khóa → /api/auth/me 401 ngay lập tức");
  await expectError(tenantB.owner.get("/api/customers"), 401, "Tenant B bị khóa → /api/customers 401 ngay lập tức");

  // Password change revokes previous sessions and rejects reuse from password_history
  const oldOwnerASession = tenantA.owner.fork("owner-a-old");
  const newOwnerAPassword = "OwnerA@New54321";
  await tenantA.owner.post("/api/auth/password/change", {
    currentPassword: OWNER_A.password,
    newPassword: newOwnerAPassword,
    confirmNewPassword: newOwnerAPassword,
  });
  await expectError(oldOwnerASession.get("/api/auth/me"), 401, "Đổi MK → session cũ 401 ngay lập tức");
  await login(tenantA.owner, OWNER_A.email, newOwnerAPassword);
  await expectError(
    tenantA.owner.post("/api/auth/password/change", {
      currentPassword: newOwnerAPassword,
      newPassword: OWNER_A.password,
      confirmNewPassword: OWNER_A.password,
    }),
    400,
    "Đổi lại mật khẩu cũ trùng password_history bị từ chối"
  );

  // UC04 neutral forgot response & wrong OTP rejection
  const forgotNeutral = await anon.post("/api/auth/password/forgot", {
    identifier: `nonexistent.${stamp}@sec.example.com`,
  }, { expect: 200 });
  assert(typeof forgotNeutral?.message === "string" && forgotNeutral.message.length > 0, "forgot password trả thông báo trung tính");
  ok("POST /api/auth/password/forgot email không tồn tại → 200 trung tính");
  await expectError(
    anon.post("/api/auth/password/reset", {
      identifier: OWNER_A.email,
      otp: "000000",
      newPassword: "Another@Password1",
      confirmNewPassword: "Another@Password1",
    }),
    400,
    "POST /api/auth/password/reset với OTP sai"
  );
});
