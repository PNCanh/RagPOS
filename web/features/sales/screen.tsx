"use client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { Button, EmptyState, Field, Modal, PageHeading, SearchInput } from "@/components/ui";
import { customerApi } from "@/features/customers/api";
import { useSession } from "@/features/session/provider";
import { ApiRequestError, errorMessage, newIdempotencyKey } from "@/lib/api";
import { formatMoney } from "@/lib/format";
import type { Customer } from "@/types/customer";
import { ORDER_STATUS_LABELS, type DiscountType, type Order, type OrderItem } from "@/types/order";
import { orderApi, pos, type PaymentMethod, type PaymentStatus, type ProductMatch } from "./api";

const PAYMENT_METHODS: { id: PaymentMethod; label: string }[] = [
  { id: "CASH", label: "Tiền mặt" },
  { id: "TRANSFER", label: "Chuyển khoản" },
];

export function SalesScreen({ id }: { id?: string }) {
  const router = useRouter();
  const { user, hasPermission } = useSession();
  const userId = user?.userId;
  const [order, setOrder] = useState<Order>();
  const [customer, setCustomer] = useState<string>();
  const [payment, setPayment] = useState<PaymentStatus>();
  const [picker, setPicker] = useState<"product" | "customer">();
  const [editing, setEditing] = useState<OrderItem>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [revision, setRevision] = useState(0);
  const lock = useRef(false);
  const generation = useRef(0);
  const createKey = useRef("");
  const refresh = () => setRevision(v => v + 1);

  useEffect(() => {
    if (!id) return;
    let stopped = false;
    const version = generation.current;
    const obsolete = () => stopped || version !== generation.current;
    let timer: ReturnType<typeof setTimeout>;
    async function load(orderId: string) {
      try {
        const data = await orderApi.get(orderId);
        if (obsolete()) return;
        setOrder(data);
        if (data.status === "COMPLETED") {
          sessionStorage.removeItem("cash:" + data.createdBy + ":" + data.orderId);
          setError("");
        }
        if (data.status === "AWAITING_PAYMENT" || data.status === "PAID_PENDING_STOCK") {
          const state = await pos.status(orderId);
          if (obsolete()) return;
          if (state.orderStatus !== data.status) {
            refresh();
            return;
          }
          setPayment(state);
          // Money is in but the stock issue did not finish: finish it here instead of asking the cashier to.
          if (data.status === "PAID_PENDING_STOCK" && data.createdBy === userId) {
            await pos.recover(orderId).catch(() => undefined);
            if (obsolete()) return;
          }
          if (state.status === "PENDING" || data.status === "PAID_PENDING_STOCK") {
            timer = setTimeout(() => load(orderId), 3000);
          }
        }
      } catch (err) {
        if (!obsolete()) {
          setError(errorMessage(err));
          setOrder(undefined);
        }
      } finally {
        if (!obsolete()) {
          lock.current = false;
          setBusy(false);
        }
      }
    }
    void load(id);
    return () => { stopped = true; clearTimeout(timer); };
  }, [id, revision, userId]);

  useEffect(() => {
    if (!id) return;
    let stopped = false;
    pos.customer(id).then(async ({ customerId }) => {
      const name = customerId ? (await customerApi.get(customerId)).fullName : "Khách vãng lai";
      if (!stopped) setCustomer(name);
    }).catch(() => { if (!stopped) setCustomer("Chưa tải được khách hàng"); });
    return () => { stopped = true; };
  }, [id, revision]);

  async function run(action: () => Promise<unknown>) {
    if (lock.current) return;
    generation.current++;
    lock.current = true;
    setBusy(true);
    setError("");
    setPicker(undefined);
    setEditing(undefined);
    try {
      await action();
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setPayment(undefined);
      refresh();
    }
  }

  async function create() {
    if (lock.current) return;
    lock.current = true;
    setBusy(true);
    setError("");
    try {
      createKey.current ||= newIdempotencyKey();
      const draft = await pos.create(createKey.current);
      router.push("/sales?orderId=" + draft.orderId);
    } catch (err) {
      setError(errorMessage(err));
      lock.current = false;
      setBusy(false);
    }
  }

  const draft = order?.status === "DRAFT";
  const editable = order?.createdBy === user?.userId;
  const awaiting = order?.status === "AWAITING_PAYMENT";
  const pending = payment?.status === "PENDING";
  const stock = order?.status === "PAID_PENDING_STOCK";

  return <>
    <PageHeading title="Bán lẻ" description={order ? order.orderNumber + " · " + ORDER_STATUS_LABELS[order.status] : "Tạo đơn hoặc tiếp tục một đơn đã lưu."}
      actions={<Link className="button button-secondary" href="/invoices">Danh sách hóa đơn</Link>} />
    {error && <div role="alert" className="form-error">{error} {id && <Button variant="secondary" disabled={busy} onClick={() => { setError(""); refresh(); }}>Tải lại đơn</Button>}</div>}
    {!id && <section className="panel panel-body stack">
      <Button disabled={busy} onClick={create}>Tạo đơn hàng mới</Button>
      <Link className="text-link" href="/invoices?status=DRAFT">Mở đơn nháp</Link>
      <Link className="text-link" href="/invoices?status=AWAITING_PAYMENT">Xem đơn chờ thanh toán</Link>
    </section>}
    {id && !order && !error && <p>Đang tải đơn hàng…</p>}
    {order && id && <div className="sales-layout">
      <section className="panel">
        <div className="panel-heading">
          <h2>Sản phẩm trong đơn</h2>
          {draft && editable && <Button disabled={busy} onClick={() => setPicker("product")}>Thêm sản phẩm</Button>}
        </div>
        {!order.items.length && <EmptyState text="Chưa có sản phẩm trong đơn." />}
        {order.items.length > 0 && <div className="table-scroll"><table>
          <thead><tr><th>Tên sản phẩm</th><th>Đơn giá</th><th>SL</th><th>Giảm</th><th>Thành tiền</th>{draft && editable && <th />}</tr></thead>
          <tbody>{order.items.map(line => <tr key={line.productId}>
            <td><strong>{line.name}</strong><p className="subtle">{line.sku}</p></td>
            <td>{formatMoney(line.unitPrice)}</td>
            <td>{line.quantity} {line.unit}</td>
            <td>{line.discountAmount > 0 ? formatMoney(line.discountAmount) : "—"}</td>
            <td><strong>{formatMoney(line.grossAmount - line.discountAmount)}</strong></td>
            {draft && editable && <td><div className="row">
              <Button variant="secondary" disabled={busy} onClick={() => setEditing(line)}>Sửa</Button>
              <Button variant="ghost" disabled={busy} onClick={() => run(() => pos.remove(id, line.productId))}>Xóa</Button>
            </div></td>}
          </tr>)}</tbody>
        </table></div>}
      </section>
      <section className="panel summary-panel">
        <h2>Tóm tắt hóa đơn</h2>
        <div className="row between"><span>{customer ?? "Đang tải khách hàng…"}</span>
          {draft && editable && <Button variant="ghost" disabled={busy} onClick={() => setPicker("customer")}>Chọn khách</Button>}
        </div>
        <div className="row between">Tiền hàng <strong>{formatMoney(order.grossAmount)}</strong></div>
        <div className="row between">Giảm theo dòng <strong>{formatMoney(order.lineDiscountAmount)}</strong></div>
        <div className="row between">Giảm hóa đơn{order.orderDiscountType === "PERCENT" ? ` (${order.orderDiscountValue}%)` : ""}
          <strong>{formatMoney(order.orderDiscountAmount)}</strong></div>
        {draft && editable && hasPermission("sales.discount.manage") && order.items.length > 0 &&
          <OrderDiscountForm order={order} busy={busy} run={run} />}
        <div className="row between total-line">Khách phải trả <strong>{formatMoney(order.totalAmount)}</strong></div>
        {draft && editable && <Button disabled={busy || !order.items.length} onClick={() => run(() => pos.confirm(id))}>Xác nhận và giữ hàng</Button>}
        {stock && <p role="status">Đã thu tiền, đang chờ xuất kho. Không thu lại.</p>}
        {editable && payment && (awaiting || stock) && <>
          {pending && <p role="status">Đang có giao dịch thanh toán trước chờ xử lý. Đơn sẽ tự cập nhật khi giao dịch đó kết thúc.</p>}
          {awaiting && !pending && payment.status !== "SUCCEEDED" && <PaymentForm order={order} busy={busy} run={run} />}
        </>}
        {editable && (draft || awaiting) && !pending && hasPermission("sales.order.cancel") &&
          <Button variant="danger" disabled={busy || (awaiting && !payment)} onClick={() => {
            const reason = window.prompt("Lý do hủy đơn")?.trim();
            if (reason) void run(() => pos.cancel(id, reason));
          }}>Hủy đơn</Button>}
        {order.status === "COMPLETED" && <strong role="status">Thanh toán thành công</strong>}
        <Link className="text-link" href={"/invoices/" + id}>{order.status === "COMPLETED" ? "Xem và in biên nhận" : "Chi tiết đơn"}</Link>
        <Link className="text-link" href="/sales">Đơn hàng mới</Link>
      </section>
      {picker && <Picker mode={picker} close={() => setPicker(undefined)}
        choose={value => run(() => {
          if (picker === "customer") return pos.link(id, value);
          const line = order.items.find(item => item.productId === value);
          return line ? pos.quantity(id, value!, line.quantity + 1) : pos.add(id, value!);
        })} />}
      {editing && <Modal title={editing.name} onClose={() => setEditing(undefined)}>
        <form className="stack" onSubmit={event => {
          event.preventDefault();
          const data = new FormData(event.currentTarget);
          const quantity = Number(data.get("quantity"));
          const discount = Number(data.get("discount"));
          void run(async () => {
            if (quantity !== editing.quantity) await pos.quantity(id, editing.productId, quantity);
            if (data.has("discount") && discount !== editing.discountAmount) await pos.discount(id, editing.productId, discount);
          });
        }}>
          <Field label="Số lượng" name="quantity" type="number" min="0.001" step="any" required defaultValue={editing.quantity} />
          {hasPermission("sales.discount.manage") && <Field label="Giảm cho cả dòng (đ)" name="discount" type="number" min="0" required defaultValue={editing.discountAmount} />}
          <Button>Lưu thay đổi</Button>
        </form>
      </Modal>}
    </div>}
  </>;
}

function OrderDiscountForm({ order, busy, run }: { order: Order; busy: boolean; run: (action: () => Promise<unknown>) => void }) {
  const [type, setType] = useState<DiscountType>(order.orderDiscountType ?? "AMOUNT");
  const [value, setValue] = useState(String(order.orderDiscountValue ?? ""));
  return <form className="stack" aria-label="Giảm giá hóa đơn" onSubmit={event => {
    event.preventDefault();
    void run(() => pos.orderDiscount(order.orderId, type, Number(value)));
  }}>
    <div className="row discount-row">
      <Field label="Mức giảm hóa đơn" type="number" min="0" max={type === "PERCENT" ? 100 : undefined} step="any"
        required value={value} onChange={event => setValue(event.target.value)} />
      <select aria-label="Kiểu giảm giá" value={type} onChange={event => setType(event.target.value as DiscountType)}>
        <option value="AMOUNT">đ</option>
        <option value="PERCENT">%</option>
      </select>
    </div>
    <div className="row">
      <Button variant="secondary" disabled={busy}>Áp dụng</Button>
      {order.orderDiscountType && <Button type="button" variant="ghost" disabled={busy}
        onClick={() => run(() => pos.clearOrderDiscount(order.orderId))}>Bỏ giảm hóa đơn</Button>}
    </div>
  </form>;
}

function PaymentForm({ order, busy, run }: { order: Order; busy: boolean; run: (action: () => Promise<unknown>) => void }) {
  // "cash:key:method" of a submission whose outcome is unknown; retried with the same key and method.
  const storage = "cash:" + order.createdBy + ":" + order.orderId;
  const [saved] = useState(() => sessionStorage.getItem(storage)?.split(":"));
  const [method, setMethod] = useState<PaymentMethod>((saved?.[2] as PaymentMethod | undefined) ?? "CASH");
  const [cash, setCash] = useState(saved?.[0] ?? String(order.totalAmount));
  const transfer = method === "TRANSFER";
  return <form className="stack" aria-label="Thanh toán" onSubmit={event => {
    event.preventDefault();
    void run(async () => {
      const key = saved?.[1] ?? newIdempotencyKey();
      const amount = transfer ? order.totalAmount : Number(cash);
      sessionStorage.setItem(storage, amount + ":" + key + ":" + method);
      try {
        await pos.pay(order.orderId, method, amount, key);
        sessionStorage.removeItem(storage);
      } catch (err) {
        if (err instanceof ApiRequestError && (err.error.status === 400 || err.error.errorCode === "PAYMENT_PENDING" ||
          (err.error.status === 409 && err.message === "Cash payment was refused"))) sessionStorage.removeItem(storage);
        throw err;
      }
    });
  }}>
    <div className="report-filter-pills method-pills" role="radiogroup" aria-label="Phương thức thanh toán">
      {PAYMENT_METHODS.map(item => <button key={item.id} type="button" role="radio" aria-checked={method === item.id}
        className={method === item.id ? "selected" : ""} disabled={!!saved} onClick={() => setMethod(item.id)}>{item.label}</button>)}
    </div>
    {transfer ? <p>Kiểm tra tài khoản đã nhận đủ <strong>{formatMoney(order.totalAmount)}</strong> rồi xác nhận.</p> : <>
      <Field label="Tiền khách đưa (đ)" type="number" required min={order.totalAmount} step="0.01" value={cash} readOnly={!!saved || order.totalAmount === 0} onChange={event => setCash(event.target.value)} />
      <p>Tiền thừa {formatMoney(Math.max(0, Number(cash) - order.totalAmount))}</p>
    </>}
    {saved && <p role="alert">Chưa rõ kết quả lần xác nhận trước. Bấm xác nhận lại để kiểm tra cùng giao dịch, không thu thêm tiền.</p>}
    <Button disabled={busy}>Xác nhận thanh toán</Button>
  </form>;
}

function Picker({ mode, choose, close }: { mode: "product" | "customer"; choose: (value: string | null) => void; close: () => void }) {
  const [query, setQuery] = useState("");
  const [items, setItems] = useState<(ProductMatch | Customer)[]>();
  const [error, setError] = useState("");
  useEffect(() => {
    let stopped = false;
    const timer = setTimeout(async () => {
      try {
        const result = mode === "product" ? await pos.products(query.trim()) :
          (await customerApi.search({ q: query.trim() || undefined, status: "ACTIVE", size: 30 })).items;
        if (!stopped) setItems(result);
      } catch (err) {
        if (!stopped) setError(errorMessage(err));
      }
    }, 250);
    return () => { stopped = true; clearTimeout(timer); };
  }, [query, mode]);
  return <Modal title={mode === "product" ? "Chọn sản phẩm" : "Chọn khách hàng"} onClose={close}>
    <SearchInput placeholder={mode === "product" ? "Tên hoặc mã SKU" : "Tên hoặc số điện thoại"} value={query}
      onChange={value => { setItems(undefined); setError(""); setQuery(value); }} />
    {error && <p role="alert" className="form-error">{error}</p>}
    {!items && !error && <p>Đang tìm…</p>}
    <div className="product-picker-list">
      {mode === "customer" && <button onClick={() => choose(null)}>Khách vãng lai</button>}
      {items?.map(item => "productId" in item ?
        <button key={item.productId} onClick={() => choose(item.productId)}>
          <strong>{item.productName}</strong><span>{item.sku} · {formatMoney(item.sellingPrice)}/{item.unitCode}</span>
        </button> :
        <button key={item.customerId} onClick={() => choose(item.customerId)}>{item.fullName} · {item.phone}</button>)}
    </div>
    {items?.length === 0 && <EmptyState text="Không tìm thấy kết quả." />}
  </Modal>;
}
