#!/usr/bin/env node
// A year of cash sales for the shop from scripts/seed-fashion-shop.mjs, sold through the public API by its two cashiers.
//
//   node scripts/seed-fashion-orders.mjs [--from 2026-01-01] [--to 2026-12-21] [--concurrency 16] [--base-url ...]
//
// Each day gets 100–200 orders (deterministic: same days → same orders), 1–3 lines, 1–3 pieces each, at a time
// between 08:00 and 22:00 Asia/Ho_Chi_Minh. The API stamps orders with the time they are sold, so the target time
// is carried in the Idempotency-Key (seed-fashion:order:YYYYMMDD-HHMMSS-NNN); scripts/seed-fashion-backdate.mjs
// then moves every order to that time. Rerun-safe: the key returns the same order, finished orders are skipped.
import { ApiError, Session, readOptions, rows, run, step, ok } from "./lib/ragpos-client.mjs";
import { SHOP, PRODUCTS } from "./lib/fashion-shop.mjs";

function mulberry32(seed) {
  return () => {
    seed = (seed + 0x6d2b79f5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const pick = (rng, weights) => {
  let r = rng() * weights.reduce((a, b) => a + b, 0);
  for (let i = 0; i < weights.length; i++) if ((r -= weights[i]) < 0) return i;
  return weights.length - 1;
};

/** The orders of one day: [{ key, lines: [[sku, qty]] }] sorted by time. */
export function ordersOfDay(day) {
  const ymd = day.replaceAll("-", "");
  const rng = mulberry32(Number(ymd));
  const count = 100 + Math.floor(rng() * 101);
  const seconds = Array.from({ length: count }, () => 8 * 3600 + Math.floor(rng() * 14 * 3600)).sort((a, b) => a - b);
  return seconds.map((s, i) => {
    const hms = [s / 3600, (s % 3600) / 60, s % 60].map((v) => String(Math.floor(v)).padStart(2, "0")).join("");
    const skus = new Set();
    const lineCount = 1 + pick(rng, [50, 35, 15]);
    while (skus.size < lineCount) skus.add(PRODUCTS[Math.floor(rng() * PRODUCTS.length)][0]);
    return { key: `seed-fashion:order:${ymd}-${hms}-${String(i + 1).padStart(3, "0")}`, lines: [...skus].map((sku) => [sku, 1 + pick(rng, [70, 22, 8])]) };
  });
}

function* days(from, to) {
  for (let d = new Date(`${from}T00:00:00Z`); d <= new Date(`${to}T00:00:00Z`); d.setUTCDate(d.getUTCDate() + 1)) {
    yield d.toISOString().slice(0, 10);
  }
}

const cashFor = (total) => Math.ceil((total + 1) / 10000) * 10000;

class Cashier {
  constructor(baseUrl, person) {
    this.person = person;
    this.session = new Session(baseUrl, person.email);
  }
  login() {
    return this.session.post("/api/auth/login", { identifier: this.person.email, password: this.person.password });
  }
  /** Signs in again once when the access token has expired mid-run. */
  async call(method, path, body, options = {}) {
    try {
      return await this.session.request(method, path, { ...options, body });
    } catch (error) {
      if (!(error instanceof ApiError) || error.status !== 401) throw error;
      await this.login();
      return this.session.request(method, path, { ...options, body });
    }
  }
}

async function sell(cashier, productIds, spec) {
  const { orderId } = await cashier.call("POST", "/api/orders", undefined, { headers: { "Idempotency-Key": spec.key }, expect: [200, 201] });
  const path = `/api/orders/${orderId}`;
  let order = await cashier.call("GET", path);
  if (order.status === "DRAFT") {
    const current = new Set(order.items.map((item) => item.productId));
    for (const [sku, quantity] of spec.lines) {
      if (!current.has(productIds.get(sku))) await cashier.call("POST", `${path}/items`, { productId: productIds.get(sku), quantity });
    }
    await cashier.call("POST", `${path}/confirm`, undefined, { expect: 204 });
    order = await cashier.call("GET", path);
  }
  if (order.status === "AWAITING_PAYMENT") {
    await cashier.call("POST", `${path}/payments/cash`, { cashReceived: cashFor(Number(order.totalAmount)) },
      { headers: { "Idempotency-Key": `${spec.key}:cash` }, expect: 204 });
    return 1;
  }
  return 0;
}

run(async () => {
  const { baseUrl, values } = readOptions({ from: { type: "string" }, to: { type: "string" }, concurrency: { type: "string" } });
  const from = values.from ?? "2026-01-01";
  const to = values.to ?? "2026-12-21";
  const concurrency = Number(values.concurrency ?? 16);
  console.log(`Đơn bán ${SHOP.tenant.businessName} ${from} → ${to} qua ${baseUrl}, ${concurrency} luồng`);

  step("Thu ngân đăng nhập");
  const cashiers = SHOP.staff.filter((p) => p.role === "SALES_STAFF").map((p) => new Cashier(baseUrl, p));
  for (const c of cashiers) await c.login();
  const owner = new Cashier(baseUrl, SHOP.owner); // cashiers may not list products
  await owner.login();
  const productIds = new Map(rows(await owner.call("GET", "/api/products?size=100")).map((p) => [p.sku, p.productId]));
  for (const [sku] of PRODUCTS) if (!productIds.has(sku)) throw new Error(`Thiếu sản phẩm ${sku}: chạy seed-fashion-shop.mjs trước`);
  ok(`${cashiers.length} thu ngân, ${productIds.size} sản phẩm`);

  step("Bán hàng theo ngày");
  const started = Date.now();
  let total = 0;
  let created = 0;
  for (const day of days(from, to)) {
    const queue = ordersOfDay(day).map((spec, i) => ({ spec, cashier: cashiers[i % cashiers.length] }));
    const failures = [];
    await Promise.all(Array.from({ length: concurrency }, async () => {
      for (let job; (job = queue.shift());) {
        try {
          const sold = await sell(job.cashier, productIds, job.spec); // not `created += await`: it reads created before awaiting
          created += sold;
        } catch (error) {
          failures.push(`${job.spec.key}: ${error.message}`);
        }
        total += 1;
      }
    }));
    const rate = (total / ((Date.now() - started) / 1000)).toFixed(1);
    console.log(`     ${day}: ${total} đơn đã xử lý (${created} mới), ${rate} đơn/giây${failures.length ? `, ${failures.length} lỗi` : ""}`);
    if (failures.length) throw new Error(`Lỗi ngày ${day}:\n  ${failures.slice(0, 5).join("\n  ")}`);
  }
  ok(`${total} đơn (${created} mới) trong ${Math.round((Date.now() - started) / 1000)}s`);
  console.log("\nTiếp theo: chờ đơn hoàn tất rồi chạy node scripts/seed-fashion-backdate.mjs");
});
