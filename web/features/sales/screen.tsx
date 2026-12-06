"use client";
import { useEffect, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Field, Icon, Modal, PageHeading, SearchInput } from "@/components/ui";
import { useSession } from "@/features/session/provider";
import { productApi } from "@/features/products/api";
import { errorMessage } from "@/lib/api";
import { formatMoney } from "@/lib/format";
import type { Product } from "@/types/product";
import type { DiscountPolicy, DiscountType, Order, OrderItem } from "@/types/order";
import { discountPolicyApi, orderApi } from "./api";

function qty(value: number, scale: number) {
  return new Intl.NumberFormat("vi-VN", { minimumFractionDigits: 0, maximumFractionDigits: scale }).format(value);
}

function stepFor(scale: number) {
  return scale > 0 ? Number((1 / 10 ** scale).toFixed(scale)) : 1;
}

/** FR-POS01..05: cashiers keep several draft orders open, pick products, apply the basic discount and attach a customer. */
export function SalesScreen() {
  const { notify, hasPermission } = useSession();
  const canManagePolicy = hasPermission("sales.discount.manage");
  const [drafts, setDrafts] = useState<Order[]>([]);
  const [activeId, setActiveId] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [picker, setPicker] = useState(false);
  const [policy, setPolicy] = useState<DiscountPolicy | null>(null);
  const [policyModal, setPolicyModal] = useState(false);

  useEffect(() => {
    let cancelled = false;
    Promise.all([orderApi.list({ status: "DRAFT", size: 50 }), discountPolicyApi.get()])
      .then(([page, currentPolicy]) => {
        if (cancelled) return;
        setDrafts(page.items);
        setActiveId(page.items[0]?.orderId ?? null);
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

  const draft = drafts.find((item) => item.orderId === activeId) ?? null;

  function replaceDraft(updated: Order) {
    setDrafts((items) => items.map((item) => (item.orderId === updated.orderId ? updated : item)));
  }

  async function run(action: () => Promise<Order>, successMessage?: string) {
    setBusy(true);
    try {
      replaceDraft(await action());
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
      setDrafts((items) => [created, ...items]);
      setActiveId(created.orderId);
    } catch (err) {
      notify(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  async function addProduct(product: Product) {
    if (!draft) return;
    const ok = await run(() => orderApi.addItem(draft.orderId, product.productId, stepFor(product.quantityScale)));
    if (ok) setPicker(false);
  }

  return (
    <>
      <PageHeading
        title="Bán lẻ"
        description="Tạo đơn nháp, thêm sản phẩm theo giá hiện hành, áp dụng giảm giá trong hạn mức và gắn khách hàng."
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
        {drafts.map((item) => (
          <button
            key={item.orderId}
            className={`order-tab ${activeId === item.orderId ? "active" : ""}`}
            onClick={() => setActiveId(item.orderId)}
          >
            {item.orderNumber}
          </button>
        ))}
        <button className="order-tab row" onClick={newDraft} disabled={busy || loading}>
          <Icon name="plus" size={16} />
          Đơn hàng mới
        </button>
      </div>
      {loading ? (
        <p className="muted">Đang tải đơn nháp...</p>
      ) : !draft ? (
        <EmptyState
          text="Chưa có đơn nháp nào. Tạo đơn mới để bắt đầu bán hàng."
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
              <Button variant="secondary" onClick={() => setPicker(true)} disabled={busy}>
                <Icon name="plus" size={16} />
                Thêm sản phẩm
              </Button>
              <span className="subtle">
                {draft.orderNumber} · <Badge tone="gray">Nháp</Badge>
              </span>
            </div>
            <section className="panel">
              <div className="panel-heading">
                <h2>Sản phẩm trong đơn</h2>
              </div>
              {draft.items.length ? (
                draft.items.map((line) => (
                  <OrderLine
                    key={line.orderItemId}
                    line={line}
                    busy={busy}
                    onQuantity={(quantity) => run(() => orderApi.updateItem(draft.orderId, line.orderItemId, quantity))}
                    onRemove={() => run(() => orderApi.removeItem(draft.orderId, line.orderItemId))}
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
            draft={draft}
            policy={policy}
            busy={busy}
            onDiscount={(type, value) => run(() => orderApi.applyDiscount(draft.orderId, type, value), "Đã áp dụng giảm giá.")}
            onCustomer={(customerId) => run(() => orderApi.setCustomer(draft.orderId, customerId))}
          />
        </div>
      )}
      {picker && draft && <ProductPicker onPick={addProduct} onClose={() => setPicker(false)} busy={busy} />}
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
  onQuantity,
  onRemove,
}: {
  line: OrderItem;
  busy: boolean;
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
      <strong title={`${qty(line.quantity, line.quantityScale)} ${line.unitCode}`}>{formatMoney(line.lineTotalAmount)}</strong>
      <button className="icon-button" aria-label={`Xóa ${line.productName} khỏi đơn`} disabled={busy} onClick={onRemove}>
        <Icon name="trash" size={16} />
      </button>
    </div>
  );
}

function Summary({
  draft,
  policy,
  busy,
  onDiscount,
  onCustomer,
}: {
  draft: Order;
  policy: DiscountPolicy | null;
  busy: boolean;
  onDiscount: (type: DiscountType, value: number) => Promise<boolean>;
  onCustomer: (customerId: string | null) => Promise<boolean>;
}) {
  const [type, setType] = useState<DiscountType>("AMOUNT");
  const [value, setValue] = useState("");
  const [customer, setCustomer] = useState("");
  const canDiscount = Boolean(policy?.configured && policy.maxPercent > 0);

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
        <Badge tone="gray">{draft.items.length} sản phẩm</Badge>
      </div>
      <div className="stack">
        <div className="row">
          <Field
            label="Mã khách hàng"
            placeholder="Khách vãng lai"
            value={customer}
            onChange={(e) => setCustomer(e.target.value)}
            disabled={busy}
          />
          <Button
            type="button"
            variant="secondary"
            disabled={busy || !customer.trim()}
            onClick={() => onCustomer(customer.trim()).then((ok) => ok && setCustomer(""))}
          >
            Gắn
          </Button>
        </div>
        {draft.customerId && (
          <p className="subtle row between">
            <span>Khách: {draft.customerId.slice(0, 8).toUpperCase()}</span>
            <button className="text-link" type="button" disabled={busy} onClick={() => onCustomer(null)}>
              Bỏ gắn
            </button>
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
            max={type === "PERCENT" ? 100 : draft.grossAmount}
            placeholder={type === "PERCENT" ? "%" : "VND"}
            value={value}
            onChange={(e) => setValue(e.target.value)}
            disabled={busy || !canDiscount || !draft.items.length}
          />
          <Button type="submit" variant="secondary" disabled={busy || !canDiscount || !draft.items.length || value === ""}>
            Áp dụng
          </Button>
        </div>
        <p className="form-note">
          {policy === null
            ? "Đang tải chính sách giảm giá..."
            : !canDiscount
              ? "Chủ hộ chưa cho phép giảm giá tại quầy."
              : `Tối đa ${policy.maxPercent}% tiền hàng${policy.maxAmount !== null ? ` và không quá ${formatMoney(policy.maxAmount)}` : ""}.`}
        </p>
      </form>
      <div className="summary-lines">
        <div className="row between">
          <span className="muted">Tiền hàng</span>
          <strong>{formatMoney(draft.grossAmount)}</strong>
        </div>
        <div className="row between">
          <span className="muted">Giảm giá</span>
          <strong>−{formatMoney(draft.discountAmount)}</strong>
        </div>
        <div className="row between total-line">
          <strong>Tổng</strong>
          <strong>{formatMoney(draft.totalAmount)}</strong>
        </div>
      </div>
      <Button className="button-full" disabled title="Xác nhận và thanh toán được nối ở bước tiếp theo của dự án.">
        <Icon name="payment" />
        Xác nhận đơn
      </Button>
      <p className="form-note">Tổng tiền do máy chủ tính; giảm giá được chia theo tỷ lệ từng dòng để phục vụ trả hàng và báo cáo.</p>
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
