// Shared helpers for the demo seed and the end-to-end smoke test: a tiny HTTP client with one cookie jar per
// signed-in user, .env parsing, polling and step logging. Node 20+ (global fetch, Headers.getSetCookie), no packages.
// Order, payment and return endpoints read only the Authorization header, auth/product/inventory accept the cookie
// too, so every request carries both (the cookie value is the same access token).
import { readFileSync, existsSync } from "node:fs";
import { parseArgs } from "node:util";

const ACCESS_COOKIE = "ragpos_access_token";

export class ApiError extends Error {
  constructor(method, path, status, body) {
    const code = body && typeof body === "object" ? (body.code ?? body.errorCode) : undefined;
    const message = body && typeof body === "object" ? body.message : String(body ?? "");
    super(`${method} ${path} → ${status}${code ? " " + code : ""}${message ? ": " + message : ""}`);
    this.name = "ApiError";
    this.status = status;
    this.errorCode = code;
    this.body = body;
  }
}

/** One signed-in user (or anonymous caller): keeps the HttpOnly cookies the gateway sets. */
export class Session {
  constructor(baseUrl, label = "anonymous") {
    this.baseUrl = baseUrl.replace(/\/$/, "");
    this.label = label;
    this.cookies = new Map();
  }

  /** A new session that starts with this one's cookies (a POS device already signed in, before a PIN login). */
  fork(label) {
    const copy = new Session(this.baseUrl, label);
    copy.cookies = new Map(this.cookies);
    return copy;
  }

  /** {@code raw: {body, contentType}} sends bytes as they are (file uploads) instead of JSON. */
  async request(method, path, { body, raw, headers = {}, expect } = {}) {
    const init = { method, headers: { Accept: "application/json", ...headers } };
    if (this.cookies.size) init.headers.Cookie = [...this.cookies].map(([k, v]) => `${k}=${v}`).join("; ");
    const token = this.cookies.get(ACCESS_COOKIE);
    if (token && !init.headers.Authorization) init.headers.Authorization = `Bearer ${token}`;
    if (body !== undefined) {
      init.headers["Content-Type"] = "application/json; charset=utf-8";
      init.body = JSON.stringify(body);
    } else if (raw !== undefined) {
      init.headers["Content-Type"] = raw.contentType;
      init.body = raw.body;
    }
    const response = await fetch(this.baseUrl + path, init);
    for (const cookie of response.headers.getSetCookie?.() ?? []) {
      const pair = cookie.split(";")[0];
      const eq = pair.indexOf("=");
      this.cookies.set(pair.slice(0, eq).trim(), pair.slice(eq + 1).trim());
    }
    const text = await response.text();
    let data;
    try {
      data = text ? JSON.parse(text) : undefined;
    } catch {
      data = text;
    }
    const allowed = expect === undefined ? response.ok : [].concat(expect).includes(response.status);
    if (!allowed) throw new ApiError(method, path, response.status, data);
    return data;
  }

  get(path, options) {
    return this.request("GET", path, options);
  }

  post(path, body, options = {}) {
    return this.request("POST", path, { ...options, body });
  }

  put(path, body, options = {}) {
    return this.request("PUT", path, { ...options, body });
  }

  patch(path, body, options = {}) {
    return this.request("PATCH", path, { ...options, body });
  }
}

/** Parses KEY=VALUE lines (comments and blanks ignored); later keys win. */
export function readEnvFile(file) {
  if (!file || !existsSync(file)) return {};
  const values = {};
  for (const line of readFileSync(file, "utf8").split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith("#")) continue;
    const eq = trimmed.indexOf("=");
    if (eq < 0) continue;
    values[trimmed.slice(0, eq).trim()] = trimmed.slice(eq + 1).trim();
  }
  return values;
}

/**
 * Common command line: --base-url (gateway), --env-file (defaults to .env, then .env.example),
 * --admin-password (else BOOTSTRAP_ADMIN_PASSWORD from the environment or the env file). The names used by
 * scripts/e2e.sh (E2E_GATEWAY_URL, E2E_ADMIN_PASSWORD, E2E_ADMIN_EMAIL) are accepted as fallbacks.
 */
export function readOptions(extra = {}) {
  const { values } = parseArgs({
    options: {
      "base-url": { type: "string" },
      "env-file": { type: "string" },
      "admin-password": { type: "string" },
      ...extra,
    },
  });
  const envFile = values["env-file"] ?? (existsSync(".env") ? ".env" : ".env.example");
  const env = { ...readEnvFile(envFile), ...process.env };
  const baseUrl = values["base-url"] ?? env.RAGPOS_BASE_URL ?? env.E2E_GATEWAY_URL ?? `http://localhost:${env.GATEWAY_PORT ?? 8080}`;
  const adminPassword = values["admin-password"] ?? env.BOOTSTRAP_ADMIN_PASSWORD ?? env.E2E_ADMIN_PASSWORD ?? "";
  if (!adminPassword) {
    throw new Error(`Thiếu mật khẩu Admin: truyền --admin-password hoặc đặt BOOTSTRAP_ADMIN_PASSWORD (đã đọc ${envFile}).`);
  }
  return { baseUrl, adminPassword, adminEmail: env.BOOTSTRAP_ADMIN_EMAIL ?? env.E2E_ADMIN_EMAIL ?? "admin@ragpos.local", env, values };
}

/** Repeats fn until it returns a truthy value or the timeout passes. */
export async function waitFor(label, fn, { timeoutMs = 60_000, intervalMs = 2_000 } = {}) {
  const deadline = Date.now() + timeoutMs;
  let last;
  for (;;) {
    last = await fn();
    if (last) return last;
    if (Date.now() >= deadline) throw new Error(`Hết thời gian chờ (${timeoutMs / 1000}s): ${label}`);
    await new Promise((resolve) => setTimeout(resolve, intervalMs));
  }
}

export function assert(condition, message) {
  if (!condition) throw new Error(`Kiểm tra thất bại: ${message}`);
}

/** Today's calendar date in the tenant time zone, as the report API expects. */
export function todayIn(timeZone = "Asia/Ho_Chi_Minh") {
  return new Intl.DateTimeFormat("en-CA", { timeZone, year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date());
}

export function money(value) {
  return Number(value);
}

let stepNo = 0;
export function step(title) {
  stepNo += 1;
  console.log(`\n[${String(stepNo).padStart(2, "0")}] ${title}`);
}

export function ok(detail) {
  console.log(`     ✔ ${detail}`);
}

/** Pages come back as {content: []} or {items: []} or a bare array (products, orders, customers); normalise to an array. */
export function rows(page) {
  if (Array.isArray(page)) return page;
  return page?.content ?? page?.items ?? [];
}

export async function run(main) {
  try {
    await main();
    console.log("\nPASS");
  } catch (error) {
    console.error(`\nFAIL: ${error.message}`);
    if (error instanceof ApiError && error.body && typeof error.body === "object") {
      console.error(JSON.stringify(error.body, null, 2));
    }
    process.exit(1);
  }
}
