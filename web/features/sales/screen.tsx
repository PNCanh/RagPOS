"use client";
import Link from "next/link";
import { useState, type FormEvent } from "react";
import {
  Badge,
  Button,
  EmptyState,
  Field,
  Icon,
  Modal,
  PageHeading,
  SearchInput,
} from "@/components/ui";
import { useDemo } from "@/features/demo/provider";
import { DEMO_TODAY } from "@/features/demo/data";
import { formatMoney, normalizeText } from "@/lib/format";
import type { Order, OrderLine, Product } from "@/types/ragpos";
type Draft = {
  id: number;
  lines: OrderLine[];
  discount: number;
  note: string;
  customer: string;
};
export function SalesScreen() {
  const { products, setProducts, orders, setOrders, storeId, notify } =
    useDemo();
  const [drafts, setDrafts] = useState<Draft[]>([
    {
      id: 1,
      lines: [
        {
          productId: "p1",
          name: "Sản phẩm A",
          sku: "SKU-001",
          price: 150000,
          quantity: 2,
        },
      ],
      discount: 0,
      note: "",
      customer: "",
    },
    { id: 2, lines: [], discount: 0, note: "", customer: "" },
  ]);
  const [active, setActive] = useState(1);
  const [counter, setCounter] = useState(3);
  const [picker, setPicker] = useState(false);
  const [search, setSearch] = useState("");
  const [checkout, setCheckout] = useState(false);
  const [method, setMethod] = useState<"cash" | "qr">("cash");
  const [cash, setCash] = useState("");
  const [error, setError] = useState("");
  const [success, setSuccess] = useState<Order | null>(null);
  const draft = drafts.find((item) => item.id === active)!;
  const subtotal = draft.lines.reduce(
    (sum, line) => sum + line.price * line.quantity,
    0,
  );
  const total = Math.max(0, subtotal - draft.discount);
  function updateDraft(values: Partial<Draft>) {
    setDrafts((items) =>
      items.map((item) => (item.id === active ? { ...item, ...values } : item)),
    );
  }
  function updateQuantity(id: string, quantity: number) {
    if (!Number.isFinite(quantity) || quantity < 1) return;
    const product = products.find((item) => item.id === id);
    if (!product || quantity > product.stock - product.reserved) {
      notify("Số lượng vượt quá tồn khả dụng.");
      return;
    }
    updateDraft({
      lines: draft.lines.map((line) =>
        line.productId === id
          ? { ...line, quantity: Math.floor(quantity) }
          : line,
      ),
    });
  }
  function addProduct(product: Product) {
    const existing = draft.lines.find((line) => line.productId === product.id);
    if (existing) updateQuantity(product.id, existing.quantity + 1);
    else if (product.stock - product.reserved > 0)
      updateDraft({
        lines: [
          ...draft.lines,
          {
            productId: product.id,
            name: product.name,
            sku: product.sku,
            price: product.price,
            quantity: 1,
          },
        ],
      });
    setPicker(false);
    setSearch("");
  }
  function finish(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!draft.lines.length || draft.discount > subtotal || total <= 0) {
      setError(
        "Đơn hàng cần có sản phẩm và tổng tiền lớn hơn 0; giảm giá không được vượt tiền hàng.",
      );
      return;
    }
    if (method === "cash" && Number(cash) < total) {
      setError("Số tiền khách đưa chưa đủ.");
      return;
    }
    if (
      draft.lines.some((line) => {
        const product = products.find((item) => item.id === line.productId);
        return !product || line.quantity > product.stock - product.reserved;
      })
    ) {
      setError("Tồn kho vừa thay đổi. Vui lòng kiểm tra lại số lượng.");
      return;
    }
    const next =
      Math.max(
        120,
        ...orders.map((item) => Number(item.code.replace(/\D/g, "")) || 0),
      ) + 1;
    const order: Order = {
      id: `demo-${next}`,
      code: `ĐH-${String(next).padStart(4, "0")}`,
      date: `${DEMO_TODAY}T15:00:00`,
      customer: draft.customer.trim() || "Khách vãng lai",
      storeId,
      lines: draft.lines.map((line) => ({ ...line })),
      discount: draft.discount,
      total,
      method,
      status: "completed",
      note: draft.note,
    };
    setOrders((items) => [order, ...items]);
    setProducts((items) =>
      items.map((product) => ({
        ...product,
        stock:
          product.stock -
          (draft.lines.find((line) => line.productId === product.id)
            ?.quantity ?? 0),
      })),
    );
    updateDraft({ lines: [], discount: 0, note: "", customer: "" });
    setCheckout(false);
    setSuccess(order);
    setError("");
  }
  const matching = products.filter((item) =>
    normalizeText(`${item.name} ${item.sku}`).includes(normalizeText(search)),
  );
  return (
    <>
      <PageHeading
        title="Bán lẻ"
        description="Tạo đơn hàng mới, thêm sản phẩm và thanh toán nhanh chóng."
      />
      <div className="order-tabs">
        {drafts.map((item) => (
          <button
            key={item.id}
            className={`order-tab ${active === item.id ? "active" : ""}`}
            onClick={() => setActive(item.id)}
          >
            Đơn hàng {item.id}
          </button>
        ))}
        <button
          className="order-tab row"
          onClick={() => {
            setDrafts((items) => [
              ...items,
              { id: counter, lines: [], discount: 0, note: "", customer: "" },
            ]);
            setActive(counter);
            setCounter(counter + 1);
          }}
        >
          <Icon name="plus" size={16} />
          Đơn hàng mới
        </button>
      </div>
      <div className="sales-layout">
        <div className="stack">
          <div className="row">
            <SearchInput
              placeholder="Nhập tên hoặc mã sản phẩm..."
              value={search}
              onChange={(value) => {
                setSearch(value);
                setPicker(true);
              }}
            />
            <Button variant="secondary" onClick={() => setPicker(true)}>
              <Icon name="plus" size={16} />
              Thêm sản phẩm
            </Button>
          </div>
          <section className="panel">
            <div className="panel-heading">
              <h2>Sản phẩm trong đơn</h2>
            </div>
            {draft.lines.length ? (
              draft.lines.map((line) => (
                <div className="order-item" key={line.productId}>
                  <div className="product-symbol">
                    <Icon name="product" size={22} />
                  </div>
                  <div className="item-description">
                    <strong>{line.name}</strong>
                    <p className="subtle">
                      {line.sku} · {formatMoney(line.price)}
                    </p>
                  </div>
                  <div className="quantity-control">
                    <button
                      aria-label={`Giảm số lượng ${line.name}`}
                      disabled={line.quantity <= 1}
                      onClick={() =>
                        updateQuantity(line.productId, line.quantity - 1)
                      }
                    >
                      −
                    </button>
                    <input
                      type="number"
                      aria-label={`Số lượng ${line.name}`}
                      min="1"
                      value={line.quantity}
                      onChange={(e) =>
                        updateQuantity(line.productId, Number(e.target.value))
                      }
                    />
                    <button
                      aria-label={`Tăng số lượng ${line.name}`}
                      onClick={() =>
                        updateQuantity(line.productId, line.quantity + 1)
                      }
                    >
                      +
                    </button>
                  </div>
                  <strong>{formatMoney(line.price * line.quantity)}</strong>
                  <button
                    className="icon-button"
                    aria-label={`Xóa ${line.name} khỏi đơn`}
                    onClick={() =>
                      updateDraft({
                        lines: draft.lines.filter(
                          (item) => item.productId !== line.productId,
                        ),
                      })
                    }
                  >
                    <Icon name="trash" size={16} />
                  </button>
                </div>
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
        <section className="panel summary-panel">
          <div className="row between">
            <h2>Tóm tắt hóa đơn</h2>
            <Badge tone="gray">{draft.lines.length} sản phẩm</Badge>
          </div>
          <Field
            label="Khách hàng"
            placeholder="Khách vãng lai"
            value={draft.customer}
            onChange={(e) => updateDraft({ customer: e.target.value })}
          />
          <label className="field">
            Ghi chú
            <textarea
              placeholder="Thêm ghi chú cho đơn hàng..."
              value={draft.note}
              onChange={(e) => updateDraft({ note: e.target.value })}
            />
          </label>
          <div className="summary-lines">
            <div className="row between">
              <span className="muted">Tạm tính</span>
              <strong>{formatMoney(subtotal)}</strong>
            </div>
            <div className="row between">
              <label htmlFor="order-discount" className="muted">
                Giảm giá
              </label>
              <input
                id="order-discount"
                style={{ width: 120 }}
                type="number"
                min="0"
                max={subtotal}
                step="1000"
                value={draft.discount}
                onChange={(e) =>
                  updateDraft({
                    discount: Math.max(0, Number(e.target.value) || 0),
                  })
                }
              />
            </div>
            <div className="row between total-line">
              <strong>Tổng</strong>
              <strong>{formatMoney(total)}</strong>
            </div>
          </div>
          {draft.discount > subtotal && (
            <p className="form-error">Giảm giá vượt tiền hàng.</p>
          )}
          <Button
            className="button-full"
            disabled={
              !draft.lines.length || draft.discount > subtotal || total <= 0
            }
            onClick={() => {
              setCash(String(total));
              setError("");
              setCheckout(true);
            }}
          >
            <Icon name="payment" />
            Thanh toán
          </Button>
        </section>
      </div>
      {picker && (
        <Modal
          title="Chọn sản phẩm"
          onClose={() => {
            setPicker(false);
            setSearch("");
          }}
          wide
        >
          <SearchInput
            placeholder="Tìm sản phẩm hoặc mã SKU"
            value={search}
            onChange={setSearch}
          />
          <div className="product-picker-list">
            {matching.map((product) => (
              <button
                key={product.id}
                disabled={product.stock - product.reserved <= 0}
                onClick={() => addProduct(product)}
              >
                <span>
                  <strong>{product.name}</strong>
                  <small className="muted" style={{ display: "block" }}>
                    {product.sku} · Khả dụng: {product.stock - product.reserved}
                  </small>
                </span>
                <strong>{formatMoney(product.price)}</strong>
              </button>
            ))}
            {!matching.length && <EmptyState />}
          </div>
        </Modal>
      )}
      {checkout && (
        <Modal title="Thanh toán đơn hàng" onClose={() => setCheckout(false)}>
          <form className="stack" onSubmit={finish}>
            <div className="row between total-line">
              <span>Tổng thanh toán</span>
              <strong>{formatMoney(total)}</strong>
            </div>
            <div className="row">
              <label className="row">
                <input
                  type="radio"
                  name="method"
                  checked={method === "cash"}
                  onChange={() => setMethod("cash")}
                />
                Tiền mặt
              </label>
              <label className="row">
                <input
                  type="radio"
                  name="method"
                  checked={method === "qr"}
                  onChange={() => setMethod("qr")}
                />
                QR
              </label>
            </div>
            {method === "cash" ? (
              <>
                <Field
                  label="Tiền khách đưa"
                  type="number"
                  min={total}
                  step="1000"
                  value={cash}
                  onChange={(e) => setCash(e.target.value)}
                  required
                />
                <div className="row between">
                  <span className="muted">Tiền thừa</span>
                  <strong>
                    {formatMoney(Math.max(0, Number(cash) - total))}
                  </strong>
                </div>
              </>
            ) : (
              <p className="form-note">
                Đang xem thử phương thức QR. Mã QR và xác nhận thanh toán thật
                sẽ được Payment Service cung cấp.
              </p>
            )}
            <p className="form-note">
              Thao tác này chỉ tạo hóa đơn mẫu và cập nhật tồn kho trong bộ nhớ
              trình duyệt.
            </p>
            {error && (
              <p className="form-error" role="alert">
                {error}
              </p>
            )}
            <div className="form-actions">
              <Button
                type="button"
                variant="secondary"
                onClick={() => setCheckout(false)}
              >
                Hủy
              </Button>
              <Button>Hoàn tất đơn mẫu</Button>
            </div>
          </form>
        </Modal>
      )}
      {success && (
        <Modal title="Đã tạo hóa đơn mẫu" onClose={() => setSuccess(null)}>
          <div className="stack">
            <p>
              {success.code} · {formatMoney(success.total)}
            </p>
            <Link
              className="button button-primary"
              href={`/invoices/${success.id}`}
              onClick={() => setSuccess(null)}
            >
              Xem chi tiết hóa đơn
            </Link>
            <Button variant="secondary" onClick={() => setSuccess(null)}>
              Tiếp tục bán hàng
            </Button>
          </div>
        </Modal>
      )}
    </>
  );
}
