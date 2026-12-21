# RagPOS — Product & Inventory Phase 1–4 Verification Checklist (Plan 07 Task 5)

- **Date:** 2026-12-21
- **Branch:** `feat/inventory-return-receiving`
- **Scope:** Plan 01–07 (Phase 1–4: Product Catalog, Inventory Core, Stock Count & Adjustments, Sales Reservations & Reconciliation, Return Receiving & T14 Hardening)
- **Spec:** [`docs/requirements/product-inventory-spec.md`](../requirements/product-inventory-spec.md) · **Plan:** [`docs/plans/07-phase4-return-receiving-hardening.md`](./07-phase4-return-receiving-hardening.md)

---

## 1. F20 & V3-07 — 4-Step Incremental Database Verification (PostgreSQL 17.10 Isolated)

- [x] **Step 1 — Baseline 001 (`bootstrap.psql`):** Clean isolated PostgreSQL cluster verified exact baseline public table counts: `product_db = 2` (`categories`, `products`), `inventory_db = 11` (9 domain + `operation_requests` + `outbox_events`).
- [x] **Step 2 — Incremental migrations + immediate verify after each step:**
  - [x] `product_db/002_product_spec_extensions.sql` → `verify_product_002.psql` (7 public tables) — **PASS**
  - [x] `product_db/003_product_attempt_actor_id.sql` → `verify_product_003.psql` (7 public tables, `attempt_actor_id NOT NULL`) — **PASS**
  - [x] `inventory_db/002_inventory_vouchers_and_alerts.sql` → `verify_inventory_002.psql` (14 public tables) — **PASS**
  - [x] `inventory_db/003_inventory_alerts_shared_schema.sql` → `verify_inventory_003.psql` (14 public tables) — **PASS**
  - [x] `inventory_db/004_stock_count_sessions.sql` → `verify_inventory_004.psql` (15 public tables) + `smoke_inventory_post_004.psql` — **PASS**
  - [x] `inventory_db/005_sales_reconciliation.sql` → `verify_inventory_005.psql` (16 public tables) + `smoke_inventory_post_005.psql` — **PASS**
  - [x] `inventory_db/006_return_receiving_incidents.sql` → `verify_inventory_006.psql` (17 public tables, `return_receipt_items_damage_reason_chk` `NOT VALID`, 3 incident/count FKs, 2 immutability triggers) — **PASS**
  - [x] `auth_db/002..003` → `verify_auth_003.psql`, `sales_db/002`, and `smoke.psql` (including `smoke_inventory.psql` **11 baseline assertions** preserved untouched) — **PASS**
  - [x] `verify.psql` verified 7/7 operational databases (`auth_db` 11, `product_db` 7, `customer_db` 1, `sales_db` 7, `payment_db` 6, `inventory_db` 17, `reporting_db` 11). *(Note: `knowledge_db/002_legal_graph.sql` requires `pgvector` extension, which is provided by Docker/CI `pgvector/pgvector:pg16` and not installed on local Windows PostgreSQL; outside Product/Inventory scope.)*
- [x] **Step 3 — Idempotent re-run:** Re-running `product_db/002..003` and `inventory_db/002..006` skipped cleanly via `ragpos_meta.schema_migrations`, with `verify_product_003.psql`, `verify_inventory_006.psql`, and `smoke_inventory.psql` (11 assertions) all **PASS**.
- [x] **Step 4 — Legacy pre-populated DB preservation (`V2-09`, `V3-07B`, `XN-DB-05`):**
  - [x] `product_db`: preserved manual SKU (`MANUAL-01`), >18-digit numeric SKU (`SP12345678901234567890`), leading-zero barcodes (`00A1`, `000999`), and `product_sku_sequences.last_number = 12` without regression on re-run.
  - [x] `inventory_db/004`: default `FAIL_ON_SHARED` preflight blocked shared `count_session_id` (`V3-07B`); explicit `ragpos.migration_004_legacy_mode = 'REMAP'` preserved both legacy `stock_counts` with 2 distinct remapped sessions + `verify_inventory_004.psql`.
  - [x] `inventory_db/005`: preflight atomically blocked `ACTIVE` legacy reservation (`XN-DB-05`); after releasing `ACTIVE` reservation, migration + `verify_inventory_005.psql` succeeded.
  - [x] `inventory_db/006`: preserved all 4 legacy `return_receipt_items` shapes (0 damaged, partial damaged with note, 100% damaged with note, damaged with `condition_note IS NULL`) with `damage_reason_code IS NULL` (not fabricated); rejected new damaged row with `damage_reason_code IS NULL` (`SQLSTATE 23514`); enforced `receipt_immutable` and `receipt_item_immutable` triggers on `UPDATE`/`DELETE`.

---

## 2. Backend & Frontend Automated Verification

| Suite | Passed | Failed | Skipped | Notes |
|---|---:|---:|---:|---|
| `product-service` (`mvnw -B verify` + `PRODUCT_TEST_JDBC_URL`) | **61** | 0 | 0 | Real PostgreSQL 17.10 |
| `inventory-service` (`mvnw -B verify` + `INVENTORY_TEST_JDBC_URL`) | **145** | 0 | 0 | Real PostgreSQL 17.10 (includes concurrency, rollback, outbox, T14, legacy `RETURN_IN` replay) |
| `order-service` (`mvnw -B verify` + `SALES_TEST_JDBC_URL`) | **103** | 0 | 0 | Real PostgreSQL 17.10 (includes `ReturnsIntegrationTests` refund `FAILED` -> `canReceiveStock=true`) |
| `api-gateway` (`mvnw -B verify`) | **8** | 0 | 0 | Edge security, OpenAPI, routing |
| Web Node unit tests (`node --experimental-strip-types --test web/tests/*.test.mts`) | **38** | 0 | 0 | `api-client`, `submission-guard`, `count-helpers`, `return-helpers`, `voucher-helpers`, product validation |
| Web Vitest (`npx vitest run`) | **87** | 0 | 0 | 12 files; includes D20-08 strict recovery lock (`NOT_FOUND`/`PROCESSING`, missing payload hash verification without guessing `expectedReceivedQuantity`, late commit, definitive `FAILED`, Sales & Inventory `PendingReceipts`) |
| Web TypeScript (`npx tsc --noEmit`) | **PASS** | 0 | 0 | 0 errors |
| Web ESLint (`npm run lint`) | **PASS** | 0 | 0 | 0 errors, 0 warnings |
| Web Production Build (`npm run build`) | **PASS** | 0 | 0 | Next.js 16.3.5 Turbopack standalone |
| `DemoProvider` removal in Product/Inventory | **PASS** | 0 | 0 | 0 references in `web/features/products/`, `web/features/inventory/`, `web/app/**/products`, `web/app/**/inventory` |

---

## 3. Full-Stack Live E2E Integration (Real HttpOnly Cookies, Zero Mocks)

Verified end-to-end across Next.js standalone (`:3000`) → `api-gateway` → `authentication-service`, `product-service`, `inventory-service`, `order-service`, `payment-service` → isolated PostgreSQL 17.10:

- [x] **Real HttpOnly Cookie Auth:** `POST /api/auth/login` issued `ragpos_access_token` (`Path=/`, `HttpOnly`, `SameSite=Lax`) and `ragpos_refresh_token` (`Path=/api/auth`, `HttpOnly`, `SameSite=Lax`); `GET /api/auth/me` returned `200` for every role without Bearer injection.
- [x] **5-Role + Cross-Tenant RBAC Matrix:**
  - `SYSTEM_ADMIN`: approved Tenant A & Tenant B; blocked (`401`) on `/api/inventory/balances`.
  - `OWNER`: created product with `initialQuantity = 10`, approved return, approved Warehouse adjustment (`S: 9 -> 8`).
  - `MANAGER`: created product (`initialQuantity = 0`, `201`), blocked (`403`) on `/api/inventory/return-receipts`.
  - `WAREHOUSE_STAFF`: blocked (`403`) on product create, received return (`201`), reported T14 incident, opened & submitted stock count (`delta = -1`), blocked (`403`) on self-approval.
  - `SALES_STAFF` (Cashier): created order → reserved → CASH payment (`COMPLETED`) → created return (`201`), blocked (`403`) on `/api/inventory/return-receipts` and `/api/inventory/operations/CONFIRM_RETURN_RECEIPT/{key}`.
  - `Cross-tenant (OWNER_B)`: blocked (`404`) on Tenant A return source; operation lookup returned `NOT_FOUND` (zero cross-tenant leakage).
- [x] **End-to-End Stock & Recovery Invariants:**
  - `onHand` timeline: `10` (initial) → `8` (`SALE_OUT -2`) → `9` (`RETURN_IN +1` sellable, `1` damaged `PHYSICAL_DAMAGE`) → `8` (`ADJUSTMENT -1`).
  - D20-08 live: lookup `SUCCEEDED`, exact replay returned identical `receiptId`, conflicting payload returned `409 IDEMPOTENCY_KEY_REUSED` (`IDEMPOTENCY_CONFLICT`).
  - DB verified: `receiptCount = 1`, `returnInCount = 1`, `damagedAlertCount = 1`, `discrepancyAlertCount = 1`, `outboxPublished = 2` (`RETURN_RECEIPT_CONFIRMED` + `RETURN_DISCREPANCY_REPORTED`).
  - After negative adjustment approval: `return_receipt_items.received_quantity = 2` unchanged, Sales `stockReturnStatus = RECEIVED` and `refundStatus = SUCCEEDED` unchanged, Sales `GET /api/returns/{id}` shows `incidents[0]`.
  - SSR pages `/login`, `/overview`, `/inventory`, `/returns`, `/sales` all returned `200`.

---

## 4. 92 Confirmed Decisions & External Dependencies

- [x] **P01–P16 (Product):** Verified across `product-service` (61/61), F20 legacy DB, Web unit/Vitest, and live E2E.
- [x] **25 Stock Count & Adjustment Decisions:** Verified across `StockCountPostgresIntegrationTest` (15/15), `stock-count-ui.test.tsx` (21/21), and live E2E T14 → count → adjustment.
- [x] **K01–K18 (Inventory Core, Vouchers, Alerts, Compensation, Ledger):** Verified across `InventoryCorePostgresIntegrationTest`, `ui-components.test.tsx`, `d6-regressions.test.tsx`, `d7-regressions.test.tsx`.
- [x] **R01–R18 (Reservations, Expiry, Reconciliation):** Verified across `ReservationPostgresIntegrationTest` (13/13), `OrderReservationPostgresIntegrationTest`, `reservation-ui.test.tsx` (4/4), and live POS flow.
- [x] **T01–T15 & F10–F12 (Return Receiving, Dual Cap, 100%-Damaged History, T14 ↔ Count, Shared Form, D20-08 Recovery):** Verified across `ReturnReceiptPostgresIntegrationTest` (15/15), `ReturnsIntegrationTests` (6/6), `return-receiving.test.tsx` (12/12), and live E2E.
- [ ] **External / Coordination Items (not blocking Product/Inventory implementation):**
  - `XN-NFR`: 500 CCU load benchmark requires team-agreed environment & test harness.
  - Order team review of `order-service` commits (`3009ee1`, `8a35360`) before PR #33 merge.
  - PR #32 (`delivery/inventory-phase1-3`) merge to `main` prior to finalizing PR #33 (`Draft`).
