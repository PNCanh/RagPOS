"use client";
import { useEffect, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Field, Icon, Modal, PageHeading, SearchInput } from "@/components/ui";
import { useSession } from "@/features/session/provider";
import { productApi } from "@/features/products/api";
import { errorMessage, fieldErrors } from "@/lib/api";
import { formatMoney } from "@/lib/format";
import type { Product } from "@/types/product";
import { ORDER_STATUS_LABELS, type DiscountPolicy, type DiscountType, type Order, type OrderItem } from "@/types/order";
import { discountPolicyApi, orderApi } from "./api";
import { CheckoutModal } from "./checkout";

function qty(value: number, scale: number) {
  return new Intl.NumberFormat("vi-VN", { minimumFractionDigits: 0, maximumFractionDigits: scale }).format(value);
}

function stepFor(scale: number) {
  return scale > 0 ? Number((1 / 10 ** scale).toFixed(scale)) : 1;
}

function byNewest(a: Order, b: Order) {
  return b.createdAt.localeCompare(a.createdAt);
}

/** FR-POS01..08: cashiers keep several orders open, build the draft, confirm it to hold stock, then collect cash or QR. */
export function SalesScreen() {
  const { notify, hasPermission } = useSession();
  const canManagePolicy = hasPermission("sales.discount.manage");
  const [orders, setOrders] = useState<Order[]>([]);
  const [activeId, setActiveId] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [picker, setPicker] = useState(false);
  const [policy, setPolicy] = useState<DiscountPolicy | null>(null);
  const [policyModal, setPolicyModal] = useState(false);
  const [checkout, setCheckout] = useState(false);

  useEffect(() => {
    let cancelled = false;
    Promise.all([
      orderApi.list({ status: "DRAFT", size: 50 }),
      orderApi.list({ status: "AWAITING_PAYMENT", size: 50 }),
      discountPolicyApi.get(),
    ])
      .then(([drafts, awaiting, currentPolicy]) => {
        if (cancelled) return;
        const open = [...drafts.items, ...awaiting.items].sort(byNewest);
        setOrders(open);
        setActiveId(open[0]?.orderId ?? null);
        setPolicy(currentPolicy);
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorMessage(err));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const order = orders.find((item) => item.orderId === activeId) ?? null;
  const editable = order?.status === "DRAFT";

  function replaceOrder(updated: Order) {
    setOrders((items) => items.map((item) => (item.orderId === updated.orderId ? updated : item)));
  }

  /** A paid order leaves the open tabs once the cashier closes the checkout dialog. */
  function closeCheckout() {
    setCheckout(false);
    if (order && order.status !== "DRAFT" && order.status !== "AWAITING_PAYMENT") {
      const rest = orders.filter((item) => item.orderId !== order.orderId);
      setOrders(rest);
      setActiveId(rest[0]?.orderId ?? null);
    }
  }

  async function run(action: () => Promise<Order>, successMessage?: string) {
    setBusy(true);
    try {
      replaceOrder(await action());
      if (successMessage) notify(successMessage);
      return true;
    } catch (err) {
      notify(errorMessage(err));
      return false;
    } finally {
      setBusy(false);
    }
  }

  async function newDraft() {
    setBusy(true);
    try {
      const created = await orderApi.createDraft();
      setOrders((items) => [created, ...items]);
      setActiveId(created.orderId);
    } catch (err) {
      notify(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  async function addProduct(product: Product) {
    if (!order) return;
    const ok = await run(() => orderApi.addItem(order.orderId, product.productId, stepFor(product.quantityScale)));
    if (ok) setPicker(false);
  }

  /** Sends the total the cashier sees; a stale screen gets a TOTAL_MISMATCH and the fresh order is reloaded. */
  async function confirm(current: Order) {
    setBusy(true);
    try {
      replaceOrder(await orderApi.confirm(current.orderId, current.totalAmount));
      notify("Đã giữ hàng. Đơn chờ thanh toán.");
    } catch (err) {
      const shortages = fieldErrors(err);
      const names = Object.keys(shortages).map((productId) => {
        const line = current.items.find((item) => item.productId === productId);
        return `${line?.productName ?? productId}: ${shortages[productId]}`;
      });
      notify(names.length ? `${errorMessage(err)} ${names.join("; ")}` : errorMessage(err));
      orderApi
        .get(current.orderId)
        .then(replaceOrder)
        .catch(() => undefined);
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <PageHeading
        title="Bán lẻ"
        description="Tạo đơn nháp, thêm sản phẩm theo giá hiện hành, áp dụng giảm giá trong hạn mức, gắn khách hàng và xác nhận để giữ hàng."
        actions={
          canManagePolicy ? (
            <Button variant="secondary" onClick={() => setPolicyModal(true)}>
              <Icon name="settings" size={16} />
              Chính sách giảm giá
            </Button>
          ) : undefined
        }
      />
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
      <div className="order-tabs">
        {orders.map((item) => (
          <button
            key={item.orderId}
            className={`order-tab ${activeId === item.orderId ? "active" : ""}`}
            onClick={() => setActiveId(item.orderId)}
            title={ORDER_STATUS_LABELS[item.status]}
          >
            {item.status === "AWAITING_PAYMENT" ? "⏳ " : ""}
            {item.orderNumber}
          </button>
        ))}
        <button className="order-tab row" onClick={newDraft} disabled={busy || loading}>
          <Icon name="plus" size={16} />
          Đơn hàng mới
        </button>
      </div>
      {loading ? (
        <p className="muted">Đang tải đơn đang mở...</p>
      ) : !order ? (
        <EmptyState
          text="Chưa có đơn nào đang mở. Tạo đơn mới để bắt đầu bán hàng."
          action={
            <Button onClick={newDraft} disabled={busy}>
              <Icon name="plus" size={16} />
              Đơn hàng mới
            </Button>
          }
        />
      ) : (
        <div className="sales-layout">
          <div className="stack">
            <div className="row">
              {editable && (
                <Button variant="secondary" onClick={() => setPicker(true)} disabled={busy}>
                  <Icon name="plus" size={16} />
                  Thêm sản phẩm
                </Button>
              )}
              <span className="subtle">
                {order.orderNumber} ·{" "}
                <Badge tone={editable ? "gray" : "amber"}>{ORDER_STATUS_LABELS[order.status]}</Badge>
              </span>
            </div>
            <section className="panel">
              <div className="panel-heading">
                <h2>Sản phẩm trong đơn</h2>
                {!editable && <span className="subtle">Đơn đã xác nhận, bấm “Quay lại sửa” để thay đổi.</span>}
              </div>
              {order.items.length ? (
                order.items.map((line) => (
                  <OrderLine
                    key={line.orderItemId}
                    line={line}
                    busy={busy}
                    readOnly={!editable}
                    onQuantity={(quantity) => run(() => orderApi.updateItem(order.orderId, line.orderItemId, quantity))}
                    onRemove={() => run(() => orderApi.removeItem(order.orderId, line.orderItemId))}
                  />
                ))
              ) : (
                <EmptyState
                  text="Chưa có sản phẩm trong đơn."
                  action={
                    <Button variant="secondary" onClick={() => setPicker(true)}>
                      Chọn sản phẩm
                    </Button>
                  }
                />
              )}
            </section>
          </div>
          <Summary
            order={order}
            policy={policy}
            busy={busy}
            editable={editable}
            onDiscount={(type, value) => run(() => orderApi.applyDiscount(order.orderId, type, value), "Đã áp dụng giảm giá.")}
            onCustomer={(customerId) => run(() => orderApi.setCustomer(order.orderId, customerId))}
            onConfirm={() => confirm(order)}
            onPay={() => setCheckout(true)}
            onReopen={() => run(() => orderApi.reopen(order.orderId), "Đã giải phóng hàng giữ, đơn về trạng thái nháp.")}
          />
        </div>
      )}
      {picker && order && editable && <ProductPicker onPick={addProduct} onClose={() => setPicker(false)} busy={busy} />}
      {checkout && order && <CheckoutModal order={order} onOrder={replaceOrder} onClose={closeCheckout} />}
      {policyModal && (
        <PolicyModal
          policy={policy}
          onSaved={(saved) => {
            setPolicy(saved);
            setPolicyModal(false);
            notify("Đã lưu chính sách giảm giá.");
          }}
          onClose={() => setPolicyModal(false)}
        />
      )}
    </>
  );
}

function OrderLine({
  line,
  busy,
  readOnly,
  onQuantity,
  onRemove,
}: {
  line: OrderItem;
  busy: boolean;
  readOnly: boolean;
  onQuantity: (quantity: number) => Promise<boolean>;
  onRemove: () => void;
}) {
  const [text, setText] = useState(String(line.quantity));
  const [editing, setEditing] = useState(false);
  const step = stepFor(line.quantityScale);
  const shown = editing ? text : String(line.quantity);

  function commit() {
    setEditing(false);
    const value = Number(text);
    if (!Number.isFinite(value) || value <= 0 || value === line.quantity) return;
    onQuantity(Number(value.toFixed(line.quantityScale)));
  }

  return (
    <div className="order-item">
      <div className="product-symbol">
        <Icon name="product" size={22} />
      </div>
      <div className="item-description">
        <strong>{line.productName}</strong>
        <p className="subtle">
          {line.sku} · {formatMoney(line.unitPrice)} / {line.unitCode}
          {line.lineDiscountAmount > 0 && <> · giảm {formatMoney(line.lineDiscountAmount)}</>}
        </p>
      </div>
      {readOnly ? (
        <span className="subtle">
          {qty(line.quantity, line.quantityScale)} {line.unitCode}
        </span>
      ) : (
        <div className="quantity-control">
          <button
            aria-label={`Giảm số lượng ${line.productName}`}
            disabled={busy || line.quantity <= step}
            onClick={() => onQuantity(Number((line.quantity - step).toFixed(line.quantityScale)))}
          >
            −
          </button>
          <input
            type="number"
            aria-label={`Số lượng ${line.productName}`}
            min={step}
            step={step}
            value={shown}
            disabled={busy}
            onFocus={() => {
              setText(String(line.quantity));
              setEditing(true);
            }}
            onChange={(e) => setText(e.target.value)}
            onBlur={commit}
            onKeyDown={(e) => {
              if (e.key === "Enter") (e.target as HTMLInputElement).blur();
            }}
          />
          <button
            aria-label={`Tăng số lượng ${line.productName}`}
            disabled={busy}
            onClick={() => onQuantity(Number((line.quantity + step).toFixed(line.quantityScale)))}
          >
            +
          </button>
        </div>
      )}
      <strong title={`${qty(line.quantity, line.quantityScale)} ${line.unitCode}`}>{formatMoney(line.lineTotalAmount)}</strong>
      {!readOnly && (
        <button className="icon-button" aria-label={`Xóa ${line.productName} khỏi đơn`} disabled={busy} onClick={onRemove}>
          <Icon name="trash" size={16} />
        </button>
      )}
    </div>
  );
}

/** Live countdown to the moment Inventory lets the hold lapse. */
function HoldCountdown({ expiresAt }: { expiresAt: string }) {
  const [now, setNow] = useState(() => Date.now());

  useEffect(() => {
    const handle = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(handle);
  }, []);

  const left = Math.max(0, Math.floor((new Date(expiresAt).getTime() - now) / 1000));
  if (left === 0) {
    return <Badge tone="red">Hết hạn giữ hàng, kho có thể đã giải phóng</Badge>;
  }
  const minutes = String(Math.floor(left / 60)).padStart(2, "0");
  const seconds = String(left % 60).padStart(2, "0");
  return (
    <Badge tone={left < 60 ? "red" : "amber"}>
      Giữ hàng còn {minutes}:{seconds}
    </Badge>
  );
}

function Summary({
  order,
  policy,
  busy,
  editable,
  onDiscount,
  onCustomer,
  onConfirm,
  onPay,
  onReopen,
}: {
  order: Order;
  policy: DiscountPolicy | null;
  busy: boolean;
  editable: boolean;
  onDiscount: (type: DiscountType, value: number) => Promise<boolean>;
  onCustomer: (customerId: string | null) => Promise<boolean>;
  onConfirm: () => void;
  onPay: () => void;
  onReopen: () => void;
}) {
  const [type, setType] = useState<DiscountType>("AMOUNT");
  const [value, setValue] = useState("");
  const [customer, setCustomer] = useState("");
  const canDiscount = Boolean(policy?.configured && policy.maxPercent > 0) && editable;

  function submitDiscount(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const amount = Number(value);
    if (!Number.isFinite(amount) || amount < 0) return;
    onDiscount(type, amount).then((ok) => {
      if (ok) setValue("");
    });
  }

  return (
    <section className="panel summary-panel">
      <div className="row between">
        <h2>Tóm tắt hóa đơn</h2>
        <Badge tone="gray">{order.items.length} sản phẩm</Badge>
      </div>
      <div className="stack">
        <div className="row">
          <Field
            label="Mã khách hàng"
            placeholder="Khách vãng lai"
            value={customer}
            onChange={(e) => setCustomer(e.target.value)}
            disabled={busy || !editable}
          />
          <Button
            type="button"
            variant="secondary"
            disabled={busy || !editable || !customer.trim()}
            onClick={() => onCustomer(customer.trim()).then((ok) => ok && setCustomer(""))}
          >
            Gắn
          </Button>
        </div>
        {order.customerId && (
          <p className="subtle row between">
            <span>Khách: {order.customerId.slice(0, 8).toUpperCase()}</span>
            {editable && (
              <button className="text-link" type="button" disabled={busy} onClick={() => onCustomer(null)}>
                Bỏ gắn
              </button>
            )}
          </p>
        )}
      </div>
      <form className="stack" onSubmit={submitDiscount}>
        <div className="row">
          <select aria-label="Loại giảm giá" value={type} onChange={(e) => setType(e.target.value as DiscountType)} disabled={busy || !canDiscount}>
            <option value="AMOUNT">Giảm số tiền</option>
            <option value="PERCENT">Giảm %</option>
          </select>
          <input
            aria-label="Giá trị giảm giá"
            type="number"
            min="0"
            step={type === "PERCENT" ? "0.5" : "1000"}
            max={type === "PERCENT" ? 100 : order.grossAmount}
            placeholder={type === "PERCENT" ? "%" : "VND"}
            value={value}
            onChange={(e) => setValue(e.target.value)}
            disabled={busy || !canDiscount || !order.items.length}
          />
          <Button type="submit" variant="secondary" disabled={busy || !canDiscount || !order.items.length || value === ""}>
            Áp dụng
          </Button>
        </div>
        <p className="form-note">
          {policy === null
            ? "Đang tải chính sách giảm giá..."
            : !policy.configured || policy.maxPercent <= 0
              ? "Chủ hộ chưa cho phép giảm giá tại quầy."
              : `Tối đa ${policy.maxPercent}% tiền hàng${policy.maxAmount !== null ? ` và không quá ${formatMoney(policy.maxAmount)}` : ""}.`}
        </p>
      </form>
      <div className="summary-lines">
        <div className="row between">
          <span className="muted">Tiền hàng</span>
          <strong>{formatMoney(order.grossAmount)}</strong>
        </div>
        <div className="row between">
          <span className="muted">Giảm giá</span>
          <strong>−{formatMoney(order.discountAmount)}</strong>
        </div>
        <div className="row between total-line">
          <strong>Tổng</strong>
          <strong>{formatMoney(order.totalAmount)}</strong>
        </div>
      </div>
      {editable ? (
        <>
          <Button className="button-full" disabled={busy || !order.items.length} onClick={onConfirm}>
            <Icon name="payment" />
            Xác nhận đơn
          </Button>
          <p className="form-note">Xác nhận sẽ giữ hàng trong kho 10 phút để chờ thanh toán; tổng tiền do máy chủ tính.</p>
        </>
      ) : (
        <>
          {order.reservationExpiresAt && (
            <div className="row between">
              <span className="muted">Giữ hàng</span>
              <HoldCountdown expiresAt={order.reservationExpiresAt} />
            </div>
          )}
          <Button className="button-full" disabled={busy} onClick={onPay}>
            <Icon name="payment" />
            Thanh toán
          </Button>
          <Button className="button-full" variant="secondary" disabled={busy} onClick={onReopen}>
            Quay lại sửa
          </Button>
          <p className="form-note">Quay lại sửa sẽ giải phóng hàng đang giữ; không mở lại được khi đã thu tiền hoặc đang có mã QR chờ.</p>
        </>
      )}
    </section>
  );
}

function ProductPicker({ onPick, onClose, busy }: { onPick: (product: Product) => void; onClose: () => void; busy: boolean }) {
  const [search, setSearch] = useState("");
  const [results, setResults] = useState<Product[]>([]);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let cancelled = false;
    const handle = setTimeout(() => {
      productApi
        .search({ q: search.trim() || undefined, status: "ACTIVE", size: 30 })
        .then((page) => {
          if (!cancelled) setResults(page.items);
        })
        .catch(() => {
          if (!cancelled) setResults([]);
        })
        .finally(() => {
          if (!cancelled) setLoading(false);
        });
    }, 250);
    return () => {
      cancelled = true;
      clearTimeout(handle);
    };
  }, [search]);

  return (
    <Modal title="Chọn sản phẩm" onClose={onClose} wide>
      <SearchInput placeholder="Tìm theo tên, SKU hoặc mã vạch" value={search} onChange={setSearch} />
      <div className="product-picker-list">
        {results.map((product) => (
          <button key={product.productId} disabled={busy} onClick={() => onPick(product)}>
            <span>
              <strong>{product.productName}</strong>
              <small className="muted" style={{ display: "block" }}>
                {product.sku} · {product.unitCode}
                {product.categoryName ? ` · ${product.categoryName}` : ""}
              </small>
            </span>
            <strong>{formatMoney(product.sellingPrice)}</strong>
          </button>
        ))}
        {!loading && !results.length && <EmptyState text="Không tìm thấy sản phẩm đang kinh doanh." />}
      </div>
    </Modal>
  );
}

function PolicyModal({
  policy,
  onSaved,
  onClose,
}: {
  policy: DiscountPolicy | null;
  onSaved: (policy: DiscountPolicy) => void;
  onClose: () => void;
}) {
  const [maxPercent, setMaxPercent] = useState(policy ? String(policy.maxPercent) : "0");
  const [maxAmount, setMaxAmount] = useState(policy?.maxAmount !== null && policy?.maxAmount !== undefined ? String(policy.maxAmount) : "");
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setSaving(true);
    setError("");
    discountPolicyApi
      .set(Number(maxPercent), maxAmount.trim() === "" ? null : Number(maxAmount))
      .then(onSaved)
      .catch((err: unknown) => setError(errorMessage(err)))
      .finally(() => setSaving(false));
  }

  return (
    <Modal title="Chính sách giảm giá tại quầy" onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        <p className="form-note">Thu ngân chỉ được giảm trong hạn mức này cho mỗi đơn. Đặt 0% để tắt giảm giá.</p>
        <Field label="Tỷ lệ giảm tối đa (% tiền hàng)" type="number" min="0" max="100" step="0.5" value={maxPercent} onChange={(e) => setMaxPercent(e.target.value)} required />
        <Field label="Số tiền giảm tối đa mỗi đơn (VND, để trống nếu không giới hạn)" type="number" min="0" step="1000" value={maxAmount} onChange={(e) => setMaxAmount(e.target.value)} />
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose}>
            Hủy
          </Button>
          <Button disabled={saving}>Lưu</Button>
        </div>
      </form>
    </Modal>
  );
}
