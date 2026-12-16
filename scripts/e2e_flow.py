#!/usr/bin/env python3
"""End-to-end flow driven only through the API gateway (stdlib only).

Used by scripts/e2e.sh. Environment:
  E2E_GATEWAY_URL     gateway base URL (e.g. http://127.0.0.1:18080)
  E2E_ADMIN_PASSWORD  password of the bootstrap SYSTEM_ADMIN (admin@ragpos.local by default)
  E2E_ADMIN_EMAIL     optional, default admin@ragpos.local

Every run registers a fresh tenant (random email/phone/tax code), so it can be repeated on the same
stack. A failed step is recorded and the run continues when later steps do not depend on it; the exit
code is non-zero when any step failed.
"""
import json
import os
import random
import subprocess
import sys
import time
import urllib.error
import urllib.request
from datetime import date, timedelta
from decimal import Decimal

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
BASE = os.environ["E2E_GATEWAY_URL"].rstrip("/")
ADMIN_EMAIL = os.environ.get("E2E_ADMIN_EMAIL", "admin@ragpos.local")
ADMIN_PASSWORD = os.environ["E2E_ADMIN_PASSWORD"]
OWNER_PASSWORD = "E2e-Passw0rd!2026x"
COOKIE = "ragpos_access_token"
POLL_SECONDS = float(os.environ.get("E2E_POLL_SECONDS", "45"))

results = []  # (name, expected, actual, ok)
state = {}


class Skip(Exception):
    pass


def http(method, path, token=None, body=None, headers=None, raw=False):
    """Returns (status, parsed_json_or_text, response_headers)."""
    data = None
    hdrs = {"Accept": "application/json"}
    if body is not None:
        data = json.dumps(body).encode()
        hdrs["Content-Type"] = "application/json"
    if token:
        hdrs["Authorization"] = "Bearer " + token
    hdrs.update(headers or {})
    req = urllib.request.Request(BASE + path, data=data, method=method, headers=hdrs)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            status, payload, rheaders = resp.status, resp.read(), resp.headers
    except urllib.error.HTTPError as err:
        status, payload, rheaders = err.code, err.read(), err.headers
    if raw:
        return status, payload, rheaders
    text = payload.decode("utf-8", "replace")
    try:
        return status, (json.loads(text) if text.strip() else None), rheaders
    except ValueError:
        return status, text, rheaders


def dec(value):
    return Decimal(str(value))


def brief(value):
    text = json.dumps(value, ensure_ascii=False) if not isinstance(value, str) else value
    return text if len(text) <= 300 else text[:300] + "..."


def step(name, expected, fn):
    """fn returns (ok, actual_description). Exceptions fail the step; Skip marks it skipped."""
    try:
        ok, actual = fn()
    except Skip as exc:
        results.append((name, expected, "SKIP: " + str(exc), None))
        print("SKIP  %-58s %s" % (name, exc))
        return False
    except Exception as exc:  # noqa: BLE001 - report and keep going
        ok, actual = False, "exception: %r" % (exc,)
    results.append((name, expected, actual, bool(ok)))
    print("%s  %-58s expected=%s actual=%s" % ("PASS" if ok else "FAIL", name, expected, actual))
    return bool(ok)


def need(*keys):
    for key in keys:
        if key not in state:
            raise Skip("needs earlier step: " + key)


def expect_status(resp, *codes):
    status = resp[0]
    return status in codes, "%s %s" % (status, brief(resp[1]) if status not in codes else "")


def poll(fn, seconds=None):
    deadline = time.time() + (seconds or POLL_SECONDS)
    last = None
    while time.time() < deadline:
        last = fn()
        if last[0]:
            return last
        time.sleep(1)
    return last


def login(identifier, password):
    status, body, headers = http("POST", "/api/auth/login", body={"identifier": identifier, "password": password})
    token = None
    for value in headers.get_all("Set-Cookie") or []:
        if value.startswith(COOKIE + "="):
            token = value.split(";", 1)[0].split("=", 1)[1]
    return status, body, token


def balance(product_id):
    status, body, _ = http("GET", "/api/inventory/balances/%s" % product_id, token=state["owner"])
    if status != 200:
        return None
    return dec(body["onHandQuantity"]), dec(body["reservedQuantity"])


def create_order(token, key):
    status, body, _ = http("POST", "/api/orders", token=token, headers={"Idempotency-Key": key})
    return status, body


def get_order(order_id):
    return http("GET", "/api/orders/%s" % order_id, token=state["owner"])


def prepare_order(tag, lines, customer_id=None):
    """draft -> items -> (customer) -> confirm; returns order id."""
    status, body = create_order(state["owner"], "e2e-%s-%s" % (state["run"], tag))
    assert status == 201, "create order %s: %s %s" % (tag, status, brief(body))
    order_id = body["orderId"]
    for product_id, qty in lines:
        s, b, _ = http("POST", "/api/orders/%s/items" % order_id, token=state["owner"],
                       body={"productId": product_id, "quantity": qty})
        assert s == 204, "add item: %s %s" % (s, brief(b))
    if customer_id:
        s, b, _ = http("PUT", "/api/orders/%s/customer" % order_id, token=state["owner"], body={"customerId": customer_id})
        assert s == 200, "attach customer: %s %s" % (s, brief(b))
    s, b, _ = http("POST", "/api/orders/%s/confirm" % order_id, token=state["owner"])
    assert s == 204, "confirm: %s %s" % (s, brief(b))
    return order_id


def main():
    run = "%06d" % random.randint(0, 999999)
    state["run"] = run
    today = date.today()
    window = "from=%s&to=%s" % (today - timedelta(days=1), today + timedelta(days=1))

    # ---- 0. gateway ----------------------------------------------------------------------------
    def s_gateway():
        deadline = time.time() + 60
        last = None
        while time.time() < deadline:
            try:
                last = http("GET", "/actuator/health/readiness")
                if last[0] == 200:
                    return True, "200"
            except OSError as exc:
                last = (0, str(exc))
            time.sleep(2)
        return False, brief(last)
    if not step("0.1 gateway readiness", "200", s_gateway):
        return

    step("0.2 protected route without token", "401",
         lambda: expect_status(http("GET", "/api/reports/revenue?" + window), 401))

    # ---- 1. tenant bootstrap -------------------------------------------------------------------
    def s_admin_login():
        status, body, token = login(ADMIN_EMAIL, ADMIN_PASSWORD)
        if status == 200 and token:
            state["admin"] = token
        return status == 200 and bool(token), "%s token=%s" % (status, bool(token))
    step("1.1 SYSTEM_ADMIN login", "200 + access cookie", s_admin_login)

    email = "e2e.%s@example.test" % run
    phone = "09%08d" % random.randint(0, 99999999)
    tax = "%010d" % random.randint(10 ** 9, 10 ** 10 - 1)

    def s_register():
        status, body, _ = http("POST", "/api/auth/register", body={
            "businessName": "E2E Shop %s" % run, "fullName": "E2E Owner", "phone": phone, "email": email,
            "taxCode": tax, "address": "1 Test Street", "password": OWNER_PASSWORD, "confirmPassword": OWNER_PASSWORD})
        if status == 201:
            state["tenant"] = body["tenantId"]
        return status == 201, "%s status=%s" % (status, body.get("status") if isinstance(body, dict) else body)
    step("1.2 register owner", "201 PENDING", s_register)

    def s_approve():
        need("admin", "tenant")
        status, body, _ = http("POST", "/api/auth/admin/tenants/%s/approve" % state["tenant"], token=state["admin"], body={})
        return status == 200, "%s status=%s" % (status, body.get("status") if isinstance(body, dict) else body)
    step("1.3 SYSTEM_ADMIN approves tenant", "200", s_approve)

    def s_owner_login():
        need("tenant")
        status, body, token = login(email, OWNER_PASSWORD)
        if status == 200 and token:
            state["owner"] = token
            perms = set(body["user"]["permissions"])
            state["perms"] = perms
            required = {"product.manage", "customer.manage", "sales.order.create", "sales.return.create",
                        "sales.return.approve", "inventory.stock_in", "inventory.return.receive", "report.view", "report.export"}
            missing = sorted(required - perms)
            return not missing, "%s role=%s missing=%s" % (status, body["user"]["role"], missing)
        return False, "%s %s" % (status, brief(body))
    step("1.4 OWNER login and permissions", "200, all required permissions", s_owner_login)

    # ---- 2. catalogue and stock ----------------------------------------------------------------
    def s_category():
        need("owner")
        status, body, _ = http("POST", "/api/categories", token=state["owner"],
                               body={"categoryName": "E2E %s" % run}, headers={"Idempotency-Key": "e2e-cat-" + run})
        if status == 201:
            state["category"] = body["categoryId"]
        return status == 201, "%s %s" % (status, brief(body) if status != 201 else "")
    step("2.1 create category", "201", s_category)

    def make_product(tag, price, qty):
        def fn():
            need("owner", "category")
            status, body, _ = http("POST", "/api/products", token=state["owner"], headers={"Idempotency-Key": "e2e-p%s-%s" % (tag, run)},
                                   body={"productName": "E2E Product %s %s" % (tag, run), "sku": "E2E-%s-%s" % (tag, run),
                                         "unitCode": "cai", "sellingPrice": price, "categoryId": state["category"],
                                         "initialQuantity": qty})
            if status == 201:
                state["product" + tag] = body["productId"]
            return status == 201, "%s %s" % (status, brief(body) if status != 201 else "")
        return fn
    step("2.2 create product A (price 100000, initial 10)", "201", make_product("A", 100000, 10))
    step("2.3 create product B (price 50000, initial 5)", "201", make_product("B", 50000, 5))

    def s_initial_stock():
        need("productA", "productB")

        def check():
            a, b = balance(state["productA"]), balance(state["productB"])
            return a == (Decimal(10), Decimal(0)) and b == (Decimal(5), Decimal(0)), "A=%s B=%s" % (a, b)
        return poll(check)
    step("2.4 initial stock visible in inventory (A 10, B 5)", "onHand A=10 B=5", s_initial_stock)

    def s_stock_in():
        need("productA")
        status, body, _ = http("POST", "/api/inventory/vouchers/stock-in", token=state["owner"],
                               headers={"Idempotency-Key": "e2e-stockin-" + run},
                               body={"reasonCode": "NEW_PURCHASE", "sourceName": "E2E supplier", "note": "e2e",
                                     "lines": [{"productId": state["productA"], "quantity": 5}]})
        bal = balance(state["productA"])
        return status == 201 and bal == (Decimal(15), Decimal(0)), "%s onHand/reserved=%s" % (status, bal)
    step("2.5 stock-in voucher +5 on A", "201, A onHand 15", s_stock_in)

    def s_customer():
        need("owner")
        status, body, _ = http("POST", "/api/customers", token=state["owner"],
                               body={"fullName": "E2E Customer " + run, "phone": "08%08d" % random.randint(0, 99999999)})
        if status == 201:
            state["customer"] = body["customerId"]
        return status == 201, "%s %s" % (status, brief(body) if status != 201 else "")
    step("2.6 create customer", "201", s_customer)

    # ---- 3. cash sale --------------------------------------------------------------------------
    def s_cash_order():
        need("productA", "productB", "customer")
        state["cashOrder"] = prepare_order("cash", [(state["productA"], 2), (state["productB"], 1)], state["customer"])
        s2, b2, _ = get_order(state["cashOrder"])
        s3, b3, _ = http("GET", "/api/orders/%s/customer" % state["cashOrder"], token=state["owner"])
        bal = balance(state["productA"])
        ok = (s3 == 200 and b3["customerId"] == state["customer"] and s2 == 200 and b2["status"] == "AWAITING_PAYMENT" and dec(b2["totalAmount"]) == 250000
              and bal == (Decimal(15), Decimal(2)))
        return ok, "customer=%s order=%s total=%s A on_hand/reserved=%s" % (s3, b2.get("status"), b2.get("totalAmount"), bal)
    step("3.1 draft + items + customer + confirm (reserve 2 A)", "customer linked, AWAITING_PAYMENT, total 250000, A reserved 2", s_cash_order)

    def s_cash_pay():
        need("cashOrder")
        status, body, _ = http("POST", "/api/orders/%s/payments/cash" % state["cashOrder"], token=state["owner"],
                               headers={"Idempotency-Key": "e2e-cashpay-" + run}, body={"cashReceived": 300000})
        s2, b2, _ = get_order(state["cashOrder"])
        bal = balance(state["productA"])
        ok = status == 204 and b2["status"] == "COMPLETED" and bal == (Decimal(13), Decimal(0))
        return ok, "pay=%s order=%s A on_hand/reserved=%s %s" % (status, b2.get("status"), bal, brief(body) if status != 204 else "")
    step("3.2 cash payment", "204, COMPLETED, A onHand 13 reserved 0", s_cash_pay)

    def s_cash_receipt():
        need("cashOrder")
        status, body, _ = http("GET", "/api/orders/%s/receipt" % state["cashOrder"], token=state["owner"])
        ok = status == 200 and dec(body["cashChange"]) == 50000 and dec(body["totalAmount"]) == 250000
        return ok, "%s change=%s" % (status, body.get("cashChange") if isinstance(body, dict) else body)
    step("3.3 cash receipt (change 50000)", "200, cashChange 50000", s_cash_receipt)

    # ---- 4. QR sale ----------------------------------------------------------------------------
    def s_qr_create():
        need("productA")
        state["qrOrder"] = prepare_order("qr", [(state["productA"], 1)])
        status, body, _ = http("POST", "/api/orders/%s/payments/qr" % state["qrOrder"], token=state["owner"],
                               headers={"Idempotency-Key": "e2e-qr-" + run})
        if status == 201:
            state["qrPayment"] = body["paymentId"]
        ok = status == 201 and body.get("status") == "PENDING" and dec(body["amount"]) == 100000 and bool(body.get("qrPayload"))
        return ok, "%s status=%s amount=%s" % (status, body.get("status"), body.get("amount")) if isinstance(body, dict) else (False, brief(body))
    step("4.1 create QR payment", "201 PENDING amount 100000 with qrPayload", s_qr_create)

    def s_qr_status_pending():
        need("qrOrder", "qrPayment")
        status, body, _ = http("GET", "/api/orders/%s/payment-status" % state["qrOrder"], token=state["owner"])
        return status == 200 and body["status"] == "PENDING", "%s %s" % (status, brief(body))
    step("4.2 payment-status while unpaid", "200 PENDING", s_qr_status_pending)

    def s_qr_then_cash():
        need("productB")
        order_id = prepare_order("mix", [(state["productB"], 1)])
        s1, b1, _ = http("POST", "/api/orders/%s/payments/qr" % order_id, token=state["owner"], headers={"Idempotency-Key": "e2e-mixqr-" + run})
        s2, b2, _ = http("POST", "/api/orders/%s/payments/cash" % order_id, token=state["owner"],
                         headers={"Idempotency-Key": "e2e-mixcash1-" + run}, body={"cashReceived": 50000})
        s3, b3, _ = get_order(order_id)
        s4, b4, _ = http("POST", "/api/orders/%s/payments/qr/cancel" % order_id, token=state["owner"])
        s5, b5, _ = http("POST", "/api/orders/%s/payments/cash" % order_id, token=state["owner"],
                         headers={"Idempotency-Key": "e2e-mixcash1-" + run}, body={"cashReceived": 50000})
        s6, b6, _ = get_order(order_id)
        state["mixOrder"] = order_id
        ok = (s1 == 201 and s2 in (409, 503) and b3["status"] == "AWAITING_PAYMENT" and s4 == 200 and s5 == 204 and b6["status"] == "COMPLETED")
        return ok, "qr=%s cash-while-QR=%s (order %s) qrCancel=%s cash-after-cancel=%s order=%s %s" % (
            s1, s2, b3.get("status"), s4, s5, b6.get("status"), brief(b5) if s5 != 204 else "")
    step("4.3 cash blocked while QR pending (409; 503 via order's cash client), same-key cash retry works after QR cancel",
         "qr 201, cash 409|503, cancel 200, cash 204, COMPLETED", s_qr_then_cash)

    def s_qr_confirm():
        need("qrPayment")
        status, body, _ = http("POST", "/api/payments/%s/mock/confirm" % state["qrPayment"], token=state["owner"])
        return status in (200, 204), "%s %s" % (status, brief(body) if status not in (200, 204) else "")
    step("4.4 mock confirm", "200/204", s_qr_confirm)

    def s_qr_done():
        need("qrOrder", "qrPayment")

        def check():
            s1, b1, _ = http("GET", "/api/orders/%s/payment-status" % state["qrOrder"], token=state["owner"])
            s2, b2, _ = get_order(state["qrOrder"])
            bal = balance(state["productA"])
            ok = (s1 == 200 and b1["status"] == "SUCCEEDED" and s2 == 200 and b2["status"] == "COMPLETED"
                  and bal == (Decimal(12), Decimal(0)))
            return ok, "status=%s order=%s A on_hand/reserved=%s" % (b1.get("status") if isinstance(b1, dict) else b1,
                                                                    b2.get("status") if isinstance(b2, dict) else b2, bal)
        return poll(check)
    step("4.5 order completes after QR success", "SUCCEEDED, COMPLETED, A onHand 12 reserved 0", s_qr_done)

    def s_qr_cancel_flow():
        need("productA")
        order_id = prepare_order("qrcancel", [(state["productA"], 1)])
        s1, b1, _ = http("POST", "/api/orders/%s/payments/qr" % order_id, token=state["owner"], headers={"Idempotency-Key": "e2e-qrc-" + run})
        s2, b2, _ = http("POST", "/api/orders/%s/payments/qr/cancel" % order_id, token=state["owner"])
        s3, b3, _ = http("POST", "/api/orders/%s/cancel" % order_id, token=state["owner"], body={"reason": "e2e cancel"})
        s4, b4, _ = get_order(order_id)
        bal = balance(state["productA"])
        ok = s1 == 201 and s2 == 200 and s3 == 204 and b4["status"] == "CANCELLED" and bal == (Decimal(12), Decimal(0))
        return ok, "qr=%s qrCancel=%s cancel=%s order=%s A on_hand/reserved=%s" % (s1, s2, s3, b4.get("status"), bal)
    step("4.6 QR cancel + order cancel releases the hold", "201,200,204, CANCELLED, A reserved 0", s_qr_cancel_flow)

    def s_webhook_bad_signature():
        status, body, _ = http("POST", "/api/payments/webhooks/MOCK_VIETQR", body={"paymentId": "x"}, headers={"X-Signature": "deadbeef"})
        return status == 401, "%s %s" % (status, brief(body) if status != 401 else "")
    step("4.7 public webhook with a wrong HMAC signature", "401", s_webhook_bad_signature)

    # ---- 5. returns ----------------------------------------------------------------------------
    def s_return_over():
        need("cashOrder")
        s, b, _ = http("POST", "/api/returns", token=state["owner"], headers={"Idempotency-Key": "e2e-retover-" + run},
                       body={"orderId": state["cashOrder"], "reason": "too many", "lines": [
                           {"orderItemId": "00000000-0000-0000-0000-000000000000", "quantity": 1}]})
        return 400 <= s < 500, "%s %s" % (s, brief(b))
    step("5.1 return with unknown order line is rejected", "4xx", s_return_over)

    def find_order_item_ids(order_id):
        status, body, _ = http("GET", "/api/orders/%s" % order_id, token=state["owner"])
        items = body.get("items", []) if isinstance(body, dict) else []
        return {item["productId"]: item.get("orderItemId") for item in items}

    def item_ids_from_db(order_id):
        """Fallback while the public order API hides orderItemId: read sales_db through the postgres container."""
        container = os.environ.get("E2E_PG_CONTAINER", "ragpos_e2e-postgres-1")
        out = subprocess.run(["docker", "exec", container, "psql", "-U", "postgres", "-d", "sales_db", "-At", "-F", "|", "-c",
                              "SELECT product_id, order_item_id FROM order_items WHERE order_id = '%s'" % order_id],
                             capture_output=True, text=True, timeout=30)
        return dict(line.split("|") for line in out.stdout.split()) if out.returncode == 0 else {}

    def s_item_ids():
        need("cashOrder")
        ids = find_order_item_ids(state["cashOrder"])
        ok = bool(ids) and all(ids.values())
        state["cashItems"] = ids if ok else item_ids_from_db(state["cashOrder"])
        return ok, "orderItemId in GET /api/orders/{id} items: %s" % ("present" if ok else "ABSENT (read from sales_db for the next steps)")
    step("5.2 order items expose orderItemId (needed to request a return)", "orderItemId present", s_item_ids)

    def s_return_create():
        need("cashItems")
        ids = state["cashItems"]
        if not ids:
            raise Skip("no orderItemId available")
        status, body, _ = http("POST", "/api/returns", token=state["owner"], headers={"Idempotency-Key": "e2e-ret1-" + run},
                               body={"orderId": state["cashOrder"], "reason": "E2E partial return", "lines": [
                                   {"orderItemId": ids[state["productA"]], "quantity": 1}]})
        if status == 201:
            state["return1"] = body
        return status == 201 and body["status"] == "REQUESTED", "%s status=%s" % (status, body.get("status") if isinstance(body, dict) else body)
    step("5.3 create return 1 (A x1)", "201 REQUESTED", s_return_create)

    def s_return_over_qty():
        need("return1", "cashItems")
        s, b, _ = http("POST", "/api/returns", token=state["owner"], headers={"Idempotency-Key": "e2e-retover2-" + run},
                       body={"orderId": state["cashOrder"], "reason": "too many", "lines": [
                           {"orderItemId": state["cashItems"][state["productA"]], "quantity": 5}]})
        return s == 409 or s == 422 or s == 400, "%s %s" % (s, brief(b))
    step("5.4 cumulative return above sold quantity is rejected", "4xx", s_return_over_qty)

    def s_return_approve():
        need("return1")
        rid = state["return1"]["returnId"]
        status, body, _ = http("POST", "/api/returns/%s/approve" % rid, token=state["owner"], body={})
        if status == 200:
            state["return1"] = body
        ok = status == 200 and body["status"] in ("APPROVED", "PROCESSING", "COMPLETED") and dec(body["refundAmount"]) == 100000
        return ok, "%s status=%s refundAmount=%s refundStatus=%s" % (status, body.get("status"), body.get("refundAmount"), body.get("refundStatus")) if isinstance(body, dict) else (False, brief(body))
    step("5.5 approve return 1 (refund 100000 via payment)", "200, refundAmount 100000", s_return_approve)

    def s_refund_done():
        need("return1")
        rid = state["return1"]["returnId"]

        def check():
            status, body, _ = http("GET", "/api/returns/%s" % rid, token=state["owner"])
            state["return1"] = body
            return status == 200 and body["refundStatus"] == "SUCCEEDED", "refundStatus=%s status=%s" % (body.get("refundStatus"), body.get("status"))
        return poll(check, 20)
    step("5.6 refund SUCCEEDED", "refundStatus SUCCEEDED", s_refund_done)

    def s_receipt():
        need("return1")
        ret = state["return1"]
        item = ret["items"][0]
        status, body, _ = http("POST", "/api/inventory/return-receipts", token=state["owner"],
                               headers={"Idempotency-Key": "e2e-rcpt1-" + run},
                               body={"returnId": ret["returnId"], "note": "e2e",
                                     "lines": [{"returnItemId": item["returnItemId"], "sellableQuantity": 1, "damagedQuantity": 0}]})
        bal = balance(state["productA"])
        return status == 201 and bal == (Decimal(13), Decimal(0)), "%s A on_hand/reserved=%s %s" % (status, bal, brief(body) if status != 201 else "")
    step("5.7 inventory return receipt (RETURN_IN, sellable 1)", "201, A onHand 13", s_receipt)

    def s_return_completed():
        need("return1")
        rid = state["return1"]["returnId"]

        def check():
            s1, b1, _ = http("GET", "/api/returns/%s" % rid, token=state["owner"])
            s2, b2, _ = get_order(state["cashOrder"])
            return (s1 == 200 and b1["status"] == "COMPLETED" and b2["status"] == "PARTIALLY_RETURNED",
                    "return=%s stockReturn=%s refund=%s order=%s" % (b1.get("status"), b1.get("stockReturnStatus"), b1.get("refundStatus"), b2.get("status")))
        return poll(check, 20)
    step("5.8 return COMPLETED, order PARTIALLY_RETURNED", "COMPLETED / PARTIALLY_RETURNED", s_return_completed)

    def s_return_idempotent():
        need("return1")
        ret = state["return1"]
        item = ret["items"][0]
        status, body, _ = http("POST", "/api/inventory/return-receipts", token=state["owner"],
                               headers={"Idempotency-Key": "e2e-rcpt1-" + run},
                               body={"returnId": ret["returnId"], "note": "e2e",
                                     "lines": [{"returnItemId": item["returnItemId"], "sellableQuantity": 1, "damagedQuantity": 0}]})
        bal = balance(state["productA"])
        return status in (200, 201) and bal == (Decimal(13), Decimal(0)), "%s A on_hand=%s (no double restock)" % (status, bal)
    step("5.9 replayed receipt does not restock twice", "A onHand still 13", s_return_idempotent)

    def s_return2():
        need("return1", "cashItems")
        ids = state["cashItems"]
        status, body, _ = http("POST", "/api/returns", token=state["owner"], headers={"Idempotency-Key": "e2e-ret2-" + run},
                               body={"orderId": state["cashOrder"], "reason": "E2E rest", "lines": [
                                   {"orderItemId": ids[state["productA"]], "quantity": 1},
                                   {"orderItemId": ids[state["productB"]], "quantity": 1}]})
        if status != 201:
            return False, "create %s %s" % (status, brief(body))
        rid = body["returnId"]
        s2, b2, _ = http("POST", "/api/returns/%s/approve" % rid, token=state["owner"], body={})
        if s2 != 200:
            return False, "approve %s %s" % (s2, brief(b2))
        state["return2"] = b2
        items = b2["items"]
        s3, b3, _ = http("POST", "/api/inventory/return-receipts", token=state["owner"], headers={"Idempotency-Key": "e2e-rcpt2-" + run},
                         body={"returnId": rid, "lines": [{"returnItemId": it["returnItemId"], "sellableQuantity": float(dec(it["approvedQuantity"])), "damagedQuantity": 0} for it in items]})
        if s3 != 201:
            return False, "receipt %s %s" % (s3, brief(b3))

        def check():
            s4, b4, _ = http("GET", "/api/returns/%s" % rid, token=state["owner"])
            s5, b5, _ = get_order(state["cashOrder"])
            return (b4.get("status") == "COMPLETED" and b5.get("status") == "RETURNED" and dec(b2["refundAmount"]) == 150000,
                    "refund=%s return=%s order=%s" % (b2.get("refundAmount"), b4.get("status"), b5.get("status")))
        return poll(check, 20)
    step("5.10 second return (A x1 + B x1) -> RETURNED", "refund 150000, COMPLETED, order RETURNED", s_return2)

    def s_stock_after_returns():
        need("return2")
        a, b = balance(state["productA"]), balance(state["productB"])
        return a == (Decimal(14), Decimal(0)) and b == (Decimal(4), Decimal(0)), "A=%s B=%s" % (a, b)
    step("5.11 stock after both returns (A 14, B 4)", "A onHand 14, B onHand 4", s_stock_after_returns)

    # ---- 6. report -----------------------------------------------------------------------------
    def s_report_revenue():
        need("owner", "return2")

        def check():
            status, body, _ = http("GET", "/api/reports/revenue?" + window, token=state["owner"])
            if status != 200:
                return False, "%s %s" % (status, brief(body))
            t = body["totals"]
            ok = dec(t["salesAmount"]) == 400000 and dec(t["refundAmount"]) == 250000 and dec(t["netAmount"]) == 150000 and t["completedOrderCount"] == 3
            return ok, "sales=%s refund=%s net=%s orders=%s sync=%s" % (t["salesAmount"], t["refundAmount"], t["netAmount"], t["completedOrderCount"], body.get("sync", {}).get("syncStatus"))
        return poll(check, 60)
    step("6.1 revenue report (outbox -> /internal/events)", "sales 400000, refund 250000, net 150000, 3 orders", s_report_revenue)

    def s_report_products():
        need("owner", "return2")
        status, body, _ = http("GET", "/api/reports/products?%s&sort=revenue" % window, token=state["owner"])
        if status != 200:
            return False, "%s %s" % (status, brief(body))
        rows = {r["productId"]: r for r in body["rows"]}
        a, b = rows.get(state["productA"]), rows.get(state["productB"])
        ok = bool(a and b) and dec(a["soldQuantity"]) == 3 and dec(a["returnedQuantity"]) == 2 and dec(b["soldQuantity"]) == 2 and dec(b["returnedQuantity"]) == 1
        return ok, "A sold/returned=%s/%s B sold/returned=%s/%s unallocatedRefund=%s" % (
            a and a["soldQuantity"], a and a["returnedQuantity"], b and b["soldQuantity"], b and b["returnedQuantity"], body.get("unallocatedRefundAmount"))
    step("6.2 product report", "A sold 3 returned 2, B sold 2 returned 1", s_report_products)

    def s_snapshot():
        need("owner", "return2")
        status, body, _ = http("POST", "/api/reports/snapshots", token=state["owner"],
                               body={"reportType": "PRODUCT", "from": str(today - timedelta(days=1)), "to": str(today + timedelta(days=1)), "sort": "revenue"})
        if status != 201:
            return False, "%s %s" % (status, brief(body))
        state["snapshot"] = body["snapshotId"]
        s2, b2, _ = http("GET", "/api/reports/snapshots/%s" % body["snapshotId"], token=state["owner"])
        return s2 == 200 and b2["snapshotId"] == body["snapshotId"], "create=%s get=%s dataVersion=%s" % (status, s2, body.get("dataVersion"))
    step("6.3 snapshot create + read", "201 then 200", s_snapshot)

    def s_export():
        need("snapshot")
        status, body, _ = http("POST", "/api/reports/exports", token=state["owner"], headers={"Idempotency-Key": "e2e-exp-" + run},
                               body={"snapshotId": state["snapshot"]})
        if status != 201:
            return False, "%s %s" % (status, brief(body))
        s2, payload, headers = http("GET", "/api/reports/exports/%s/file" % body["exportId"], token=state["owner"], raw=True)
        text = payload.decode("utf-8", "replace") if isinstance(payload, bytes) else str(payload)
        ctype = headers.get("Content-Type", "")
        ok = (body.get("status") == "READY" and s2 == 200 and "text/csv" in ctype and payload.startswith(b"\xef\xbb\xbf")
              and "E2E-A-%s" % run in text and "E2E-B-%s" % run in text)
        return ok, "export=%s/%s file=%s %s bom=%s skuInCsv=%s" % (status, body.get("status"), s2, ctype, payload.startswith(b"\xef\xbb\xbf"), "E2E-A-%s" % run in text)
    step("6.4 CSV export", "201 READY, 200 text/csv with BOM and SKUs", s_export)

    def s_tenant_isolation():
        need("owner")
        # a second tenant must not see the first tenant's figures
        status, body, _ = http("GET", "/api/reports/revenue?" + window, token=state["admin"]) if "admin" in state else (0, None, None)
        return status in (401, 403), "SYSTEM_ADMIN (no report.view) -> %s" % status
    step("6.5 SYSTEM_ADMIN cannot read tenant reports", "401/403", s_tenant_isolation)


def report():
    failed = [r for r in results if r[3] is False]
    skipped = [r for r in results if r[3] is None]
    print("\n%d steps: %d PASS, %d FAIL, %d SKIP" % (len(results), len([r for r in results if r[3]]), len(failed), len(skipped)))
    for name, expected, actual, _ in failed:
        print("  FAILED %s: expected %s, actual %s" % (name, expected, actual))
    return 1 if failed or skipped else 0


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:  # noqa: BLE001
        print("ABORTED: %r" % (exc,))
        results.append(("abort", "no exception", repr(exc), False))
    sys.exit(report())
