#!/usr/bin/env node
// Moves the orders sold by scripts/seed-fashion-orders.mjs to the time carried in their Idempotency-Key
// (seed-fashion:order:YYYYMMDD-HHMMSS-NNN, Asia/Ho_Chi_Minh), then rebuilds the tenant's daily report tables.
// The API can only sell "now"; this is the one step that writes to the databases directly (local stack only).
//
//   node scripts/seed-fashion-backdate.mjs [--wait-minutes 15]
//
// Per order, every timestamp is shifted by the same delta (target − completed_at), so the order's own timeline
// (created → confirmed → paid → completed) is kept: sales orders/items/history, payment, stock reservation and
// stock transactions, report facts. Also dates the shop's catalog and opening stock to 2025-12-31 08:00 and sets
// the opening stock to the figures in lib/fashion-shop.mjs (run it only while nothing else sells for the shop).
// Rerun-safe: a row is shifted only while it is still more than an hour after its target. Runs as the postgres
// superuser with session_replication_role = replica, because order_history, stock_transactions and
// reservation_history are append-only by trigger; only timestamps change, never keys.
import { spawnSync } from "node:child_process";
import { parseArgs } from "node:util";
import { ok, run, step } from "./lib/ragpos-client.mjs";
import { PRODUCTS } from "./lib/fashion-shop.mjs";

const COMPOSE = ["compose", "--env-file", ".env", "-f", "compose.local.yaml", "exec", "-T", "postgres"];
const KEY = "seed-fashion:order:%";
const CATALOG_DATE = "2025-12-31 08:00:00+07";

function psql(db, sql) {
  const result = spawnSync("docker", [...COMPOSE, "psql", "-U", "postgres", "-d", db, "-v", "ON_ERROR_STOP=1", "-AtqX"],
    { input: sql, encoding: "utf8", maxBuffer: 256 * 1024 * 1024 });
  if (result.status !== 0) throw new Error(`psql ${db}: ${result.stderr || result.error}`);
  return result.stdout.trim();
}

/** A transaction that loads the mapping (order_id, delta, target) into temp table m, then runs body. */
const withMapping = (csv, body) => `
SET session_replication_role = replica;
BEGIN;
CREATE TEMP TABLE m (order_id uuid PRIMARY KEY, d interval NOT NULL, target timestamptz NOT NULL) ON COMMIT DROP;
COPY m FROM STDIN (FORMAT csv);
${csv}
\\.
${body}
COMMIT;
`;

run(async () => {
  const { values } = parseArgs({ options: { "wait-minutes": { type: "string" } } });
  const waitMinutes = Number(values["wait-minutes"] ?? 15);

  step("Tìm đơn seed và tenant");
  const [tenantId, completed, other] = psql("sales_db", `
    SELECT r.tenant_id, count(*) FILTER (WHERE o.status = 'COMPLETED'), count(*) FILTER (WHERE o.status <> 'COMPLETED')
    FROM operation_requests r JOIN orders o ON o.order_id = (r.result_data->>'order_id')::uuid
    WHERE r.operation_type = 'CREATE_ORDER' AND r.request_key LIKE '${KEY}' GROUP BY r.tenant_id`).split("|");
  if (!tenantId) throw new Error("Không có đơn seed-fashion: chạy seed-fashion-orders.mjs trước");
  ok(`tenant ${tenantId}: ${completed} đơn COMPLETED, ${other} đơn trạng thái khác (bỏ qua)`);

  step("Chờ báo cáo nhận đủ đơn");
  const deadline = Date.now() + waitMinutes * 60_000;
  for (;;) {
    const inReport = Number(psql("reporting_db", `SELECT count(*) FROM report_orders WHERE tenant_id = '${tenantId}'`));
    if (inReport >= Number(completed)) {
      ok(`report_orders có ${inReport} đơn`);
      break;
    }
    if (Date.now() > deadline) throw new Error(`Báo cáo mới có ${inReport}/${completed} đơn sau ${waitMinutes} phút`);
    console.log(`     … report_orders ${inReport}/${completed}`);
    await new Promise((resolve) => setTimeout(resolve, 15_000));
  }

  step("Tính độ lệch thời gian mỗi đơn");
  const csv = psql("sales_db", `
    SET timezone = 'Asia/Ho_Chi_Minh';
    COPY (
      SELECT order_id, target - completed_at, target FROM (
        SELECT o.order_id, o.completed_at, to_timestamp(substr(r.request_key, 20, 15), 'YYYYMMDD-HH24MISS') AS target
        FROM operation_requests r JOIN orders o ON o.order_id = (r.result_data->>'order_id')::uuid
        WHERE r.operation_type = 'CREATE_ORDER' AND r.request_key LIKE '${KEY}' AND o.status = 'COMPLETED'
      ) x WHERE completed_at > target + interval '1 hour'
    ) TO STDOUT (FORMAT csv)`);
  const pending = csv ? csv.split("\n").length : 0;
  ok(`${pending} đơn cần lùi ngày`);

  if (pending) {
    // Sales goes last: it is the source of the mapping, so a failure before it leaves the run repeatable.
    step("payment_db");
    psql("payment_db", withMapping(csv, `
      UPDATE payments p SET created_at = created_at + m.d, updated_at = updated_at + m.d,
             paid_at = paid_at + m.d, expires_at = expires_at + m.d
      FROM m WHERE p.order_id = m.order_id AND p.created_at > m.target + interval '1 hour';`));
    ok("payments");

    step("inventory_db");
    psql("inventory_db", withMapping(csv, `
      UPDATE reservation_history h SET occurred_at = occurred_at + m.d
      FROM stock_reservations r JOIN m ON m.order_id = r.order_id
      WHERE h.reservation_id = r.reservation_id AND h.occurred_at > m.target + interval '1 hour';
      UPDATE stock_reservations r SET created_at = created_at + m.d, updated_at = updated_at + m.d, expires_at = expires_at + m.d,
             committed_at = committed_at + m.d, released_at = released_at + m.d, last_reconciliation_at = last_reconciliation_at + m.d
      FROM m WHERE r.order_id = m.order_id AND r.created_at > m.target + interval '1 hour';
      UPDATE stock_reservation_items i SET created_at = created_at + m.d
      FROM m WHERE i.order_id = m.order_id AND i.created_at > m.target + interval '1 hour';
      UPDATE reservation_reconciliations c SET occurred_at = occurred_at + m.d
      FROM m WHERE c.order_id = m.order_id AND c.occurred_at > m.target + interval '1 hour';
      UPDATE stock_transactions t SET occurred_at = occurred_at + m.d
      FROM m WHERE t.order_id = m.order_id AND t.occurred_at > m.target + interval '1 hour';`));
    ok("reservations, stock transactions");

    step("reporting_db");
    psql("reporting_db", withMapping(csv, `
      UPDATE report_orders o SET completed_at = completed_at + m.d, recorded_at = recorded_at + m.d
      FROM m WHERE o.order_id = m.order_id AND o.completed_at > m.target + interval '1 hour';
      UPDATE report_order_items i SET recorded_at = recorded_at + m.d
      FROM m WHERE i.order_id = m.order_id AND i.recorded_at > m.target + interval '1 hour';`));
    ok("report_orders, report_order_items");

    step("sales_db");
    psql("sales_db", withMapping(csv, `
      UPDATE order_history h SET occurred_at = occurred_at + m.d
      FROM m WHERE h.order_id = m.order_id AND h.occurred_at > m.target + interval '1 hour';
      UPDATE order_items i SET created_at = created_at + m.d, updated_at = updated_at + m.d
      FROM m WHERE i.order_id = m.order_id AND i.created_at > m.target + interval '1 hour';
      UPDATE orders o SET created_at = created_at + m.d, updated_at = updated_at + m.d, confirmed_at = confirmed_at + m.d,
             paid_at = paid_at + m.d, completed_at = completed_at + m.d
      FROM m WHERE o.order_id = m.order_id AND o.completed_at > m.target + interval '1 hour';`));
    ok("orders, order_items, order_history");
  }

  step("Danh mục và tồn đầu kỳ: ngày 2025-12-31");
  psql("product_db", `
    UPDATE categories SET created_at = '${CATALOG_DATE}', updated_at = '${CATALOG_DATE}'
    WHERE tenant_id = '${tenantId}' AND created_at > '${CATALOG_DATE}';
    UPDATE products SET created_at = '${CATALOG_DATE}', updated_at = '${CATALOG_DATE}', price_updated_at = '${CATALOG_DATE}'
    WHERE tenant_id = '${tenantId}' AND created_at > '${CATALOG_DATE}';`);
  psql("inventory_db", `
    SET session_replication_role = replica;
    UPDATE stock_transactions SET occurred_at = '${CATALOG_DATE}'
    WHERE tenant_id = '${tenantId}' AND is_initial_stock AND occurred_at > '${CATALOG_DATE}';
    UPDATE stock_vouchers v SET created_at = '${CATALOG_DATE}'
    FROM stock_transactions t WHERE t.tenant_id = v.tenant_id AND t.voucher_id = v.voucher_id
      AND v.tenant_id = '${tenantId}' AND t.is_initial_stock AND v.created_at > '${CATALOG_DATE}';
    UPDATE inventory_balances SET created_at = '${CATALOG_DATE}'
    WHERE tenant_id = '${tenantId}' AND created_at > '${CATALOG_DATE}';`);
  ok("products, categories, opening stock");

  step("Tồn đầu kỳ theo lib/fashion-shop.mjs");
  // Raises (or lowers) each opening stock-in to the configured figure as if the product had been opened with it:
  // the same amount is added to every later ledger row's before/after and to the balance, so the ledger still adds up.
  const opening = new Map(PRODUCTS.map(([sku, , , , , qty]) => [sku, qty]));
  const ids = psql("product_db", `SELECT product_id, sku FROM products WHERE tenant_id = '${tenantId}'`).split("\n")
    .map((line) => line.split("|")).filter(([, sku]) => opening.has(sku));
  const openingCsv = ids.map(([id, sku]) => `${id},${opening.get(sku)}`).join("\n");
  const changed = psql("inventory_db", `
    SET session_replication_role = replica;
    BEGIN;
    CREATE TEMP TABLE w (product_id uuid PRIMARY KEY, opening numeric NOT NULL) ON COMMIT DROP;
    COPY w FROM STDIN (FORMAT csv);
${openingCsv}
\\.
    CREATE TEMP TABLE x ON COMMIT DROP AS
      SELECT t.product_id, w.opening - t.quantity_delta AS extra FROM stock_transactions t JOIN w USING (product_id)
      WHERE t.tenant_id = '${tenantId}' AND t.is_initial_stock AND t.quantity_delta <> w.opening;
    UPDATE stock_transactions t SET quantity_delta = quantity_delta + x.extra, on_hand_after = on_hand_after + x.extra
      FROM x WHERE t.tenant_id = '${tenantId}' AND t.product_id = x.product_id AND t.is_initial_stock;
    UPDATE stock_transactions t SET on_hand_before = on_hand_before + x.extra, on_hand_after = on_hand_after + x.extra
      FROM x WHERE t.tenant_id = '${tenantId}' AND t.product_id = x.product_id AND NOT t.is_initial_stock;
    UPDATE inventory_balances b SET on_hand_quantity = on_hand_quantity + x.extra, version = version + 1, updated_at = now()
      FROM x WHERE b.tenant_id = '${tenantId}' AND b.product_id = x.product_id;
    SELECT count(*) FROM x;
    COMMIT;`);
  psql("product_db", ids.map(([id, sku]) =>
    `UPDATE product_initial_stock_intents SET initial_quantity = ${opening.get(sku)} WHERE product_id = '${id}';`).join("\n"));
  ok(`${changed} sản phẩm đổi tồn đầu kỳ (${Math.min(...opening.values())}–${Math.max(...opening.values())})`);

  step("Sổ kho: số dư chạy theo thứ tự thời gian mới");
  // Orders were sold concurrently, so after the move their stock rows are not in balance order within a day.
  // The shop's ledger starts at 0, so each row's balance is the running sum of deltas up to it; the last one is unchanged.
  const reordered = psql("inventory_db", `
    SET session_replication_role = replica;
    WITH r AS (
      SELECT transaction_id, sum(quantity_delta) OVER (PARTITION BY product_id ORDER BY occurred_at, transaction_id) AS run
      FROM stock_transactions WHERE tenant_id = '${tenantId}'
    ), u AS (
      UPDATE stock_transactions t SET on_hand_before = r.run - t.quantity_delta, on_hand_after = r.run
      FROM r WHERE t.transaction_id = r.transaction_id AND t.on_hand_after <> r.run RETURNING 1
    ) SELECT count(*) FROM u;`);
  ok(`${reordered} dòng sổ kho tính lại số dư`);

  step("Dựng lại doanh thu theo ngày");
  // Same figures ReportIngestService adds up event by event, regrouped by the new dates; refunds included.
  const summary = psql("reporting_db", `
    BEGIN;
    UPDATE report_sync_state SET data_version = data_version + 1, last_data_applied_at = now(), updated_at = now()
    WHERE tenant_id = '${tenantId}';
    CREATE TEMP TABLE s ON COMMIT DROP AS SELECT time_zone AS tz, currency, data_version AS v FROM report_sync_state WHERE tenant_id = '${tenantId}';
    DELETE FROM daily_revenue WHERE tenant_id = '${tenantId}';
    DELETE FROM daily_product_revenue WHERE tenant_id = '${tenantId}';
    INSERT INTO daily_revenue (tenant_id, report_date, time_zone, currency, sales_amount, refund_amount, completed_order_count, data_version)
    SELECT '${tenantId}', day, s.tz, x.currency, sum(sales), sum(refund), sum(n), s.v
    FROM s, (
      SELECT (completed_at AT TIME ZONE s.tz)::date AS day, o.currency, total_amount AS sales, 0 AS refund, 1 AS n
      FROM report_orders o, s WHERE o.tenant_id = '${tenantId}'
      UNION ALL
      SELECT (refunded_at AT TIME ZONE s.tz)::date, r.currency, 0, amount, 0
      FROM report_refunds r, s WHERE r.tenant_id = '${tenantId}'
    ) x GROUP BY day, s.tz, x.currency, s.v;
    INSERT INTO daily_product_revenue (tenant_id, report_date, time_zone, currency, product_id, unit_code,
                                       sold_quantity, returned_quantity, sales_amount, refund_amount, data_version)
    SELECT '${tenantId}', day, s.tz, x.currency, product_id, min(unit), sum(sold), sum(returned), sum(sales), sum(refund), s.v
    FROM s, (
      SELECT (o.completed_at AT TIME ZONE s.tz)::date AS day, o.currency, i.product_id, i.unit_snapshot AS unit,
             i.quantity AS sold, 0 AS returned, i.line_total_amount AS sales, 0 AS refund
      FROM report_order_items i JOIN report_orders o USING (tenant_id, order_id), s WHERE i.tenant_id = '${tenantId}'
      UNION ALL
      SELECT (r.refunded_at AT TIME ZONE s.tz)::date, r.currency, i.product_id, i.unit_snapshot, 0, ri.returned_quantity, 0, ri.allocated_amount
      FROM report_refund_items ri JOIN report_refunds r USING (tenant_id, refund_id)
           JOIN report_order_items i ON i.tenant_id = ri.tenant_id AND i.order_item_id = ri.order_item_id, s
      WHERE ri.tenant_id = '${tenantId}'
    ) x GROUP BY day, s.tz, x.currency, product_id, s.v;
    COMMIT;
    SELECT count(*), min(report_date), max(report_date), sum(completed_order_count), sum(sales_amount)
    FROM daily_revenue WHERE tenant_id = '${tenantId}';`);
  const [days, first, last, orders, sales] = summary.split("|");
  ok(`${days} ngày (${first} → ${last}), ${orders} đơn, doanh thu ${Number(sales).toLocaleString("vi-VN")}đ`);
});
