"use client";
import { unitLabel } from "@/features/products/validation";
import { CancelOrder } from "@/features/sales/cancel-order";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { QRCodeSVG } from "qrcode.react";
import { Button, EmptyState, Field, Modal, PageHeading, SearchInput } from "@/components/ui";
import { customerApi } from "@/features/customers/api";
import { useSession } from "@/features/session/provider";
import { ApiRequestError, errorMessage, newIdempotencyKey } from "@/lib/api";
import { formatMoney } from "@/lib/format";
import type { Customer } from "@/types/customer";
import { ORDER_STATUS_LABELS, type Order, type OrderItem } from "@/types/order";
import { loadCounts, StockNotice, useCounts } from "./stock";
import { orderApi, pos, type PaymentStatus, type ProductMatch } from "./api";

export function SalesScreen({ id, mockEnabled = false }: { id?: string; mockEnabled?: boolean }) {
  const router = useRouter();
  const { user, hasPermission } = useSession();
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
  const qrKey = useRef("");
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
  }, [id, revision]);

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
      const affected = err instanceof ApiRequestError && err.error.errorCode === "PRODUCT_COUNT_IN_PROGRESS"
        ? order?.items.filter(item => err.error.lineErrors?.some(line => line.productId === item.productId)) : [];
      setError([affected?.map(item => item.sku).join(", "), errorMessage(err)].filter(Boolean).join(" · "));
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

  const [reviseId, setReviseId] = useState<string>();
  const [matches, setMatches] = useState<string[]>([]);
  const draft = order?.status === "DRAFT";
  const cart = draft ? order.items.map(item => item.productId) : [];
  const counts = useCounts(picker === "product" ? cart.concat(matches) : cart, revision);
  const locked = (productId: string) => counts.data?.get(productId)?.isBeingCounted;
  const editable = order?.createdBy === user?.userId;
  const awaiting = order?.status === "AWAITING_PAYMENT";
  const pending = payment?.status === "PENDING";
  const stock = order?.status === "PAID_PENDING_STOCK";

  const revisionKey = "revise:" + user?.userId + ":" + id;
  const recoveringRevision = editable && !!order && !!sessionStorage.getItem(revisionKey);

  function revise(orderId: string) {
    setReviseId(undefined);
    void run(async () => {
      sessionStorage.setItem(revisionKey, "pending");
      try {
        const draft = await pos.revise(orderId);
        router.replace("/sales?orderId=" + draft.orderId);
        sessionStorage.removeItem(revisionKey);
      } catch (err) {
        if (err instanceof ApiRequestError && err.error.status >= 400 && err.error.status < 500) {
          sessionStorage.removeItem(revisionKey);
        }
        throw err;
      }
    });
  }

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
    {order && order.orderId === id && id && <div className="sales-layout">
      <section className="panel">
        <div className="panel-heading">
          <h2>Sản phẩm trong đơn</h2>
          {draft && editable && <Button disabled={busy} onClick={() => setPicker("product")}>Thêm sản phẩm</Button>}
        </div>
        {draft && counts.unavailable && <p role="status">Chưa thể kiểm tra trạng thái kho</p>}
        {!order.items.length && <EmptyState text="Chưa có sản phẩm trong đơn." />}
        {order.items.map(line => <div className="order-item" key={line.productId}>
          <div className="item-description">
            <strong>{line.name}</strong>
            <p className="subtle">{line.sku} · {line.quantity} {unitLabel(line.unit)} × {formatMoney(line.unitPrice)}</p>
            {draft && <StockNotice state={counts.data?.get(line.productId)} />}
            {line.discountAmount > 0 && <p>Giảm {formatMoney(line.discountAmount)}</p>}
          </div>
          <strong>{formatMoney(line.totalAmount)}</strong>
          {draft && editable && <>
            <Button variant="secondary" disabled={busy || locked(line.productId)} onClick={() => setEditing(line)}>Sửa</Button>
            <Button variant="ghost" disabled={busy} onClick={() => run(() => pos.remove(id, line.productId))}>Xóa</Button>
          </>}
        </div>)}
      </section>
      <section className="panel summary-panel">
        <h2>Tóm tắt hóa đơn</h2>
        <div className="row between"><span>{customer ?? "Đang tải khách hàng…"}</span>
          {draft && editable && <Button variant="ghost" disabled={busy} onClick={() => setPicker("customer")}>Chọn khách</Button>}
        </div>
        <div className="row between">Tiền hàng <strong>{formatMoney(order.grossAmount)}</strong></div>
        <div className="row between">Giảm giá <strong>{formatMoney(order.discountAmount)}</strong></div>
        <div className="row between total-line">Tổng <strong>{formatMoney(order.totalAmount)}</strong></div>
        {draft && editable && <Button disabled={busy || !cart.length || cart.some(locked)} onClick={() => run(async () => {
          const latest = await loadCounts(cart).catch(() => undefined);
          if (cart.some(pid => latest?.get(pid)?.isBeingCounted)) {
            throw new Error("Có sản phẩm đang kiểm kê. Hãy bỏ dòng bị khóa hoặc đợi kết thúc kiểm kê.");
          }
          await pos.confirm(id);
        })}>Xác nhận và giữ hàng</Button>}
        {stock && <p role="status">Đã thu tiền, đang chờ xuất kho. Không thu lại.</p>}
        {recoveringRevision && awaiting && !pending &&
          <p role="alert">Chưa rõ kết quả sửa đơn. Hãy thử lại để mở đúng nháp.</p>}
        {editable && payment && (!recoveringRevision || pending || stock) && (awaiting || stock) && <>
          {pending && <div className="stack">
            <strong>QR mô phỏng · Không chuyển tiền thật</strong>
            {payment.qrPayload && <QRCodeSVG value={payment.qrPayload} size={208} marginSize={4} />}
            <p>Chờ xác nhận từ Payment {payment.expiresAt && "đến " + new Date(payment.expiresAt).toLocaleTimeString("vi-VN")}</p>
            {mockEnabled && awaiting && payment.paymentId && <Button disabled={busy}
              onClick={() => run(() => pos.simulate(payment.paymentId!))}>Mô phỏng ngân hàng xác nhận</Button>}
            {awaiting && <Button variant="secondary" disabled={busy} onClick={() => run(async () => { await pos.cancelQr(id); qrKey.current = ""; })}>Hủy QR</Button>}
          </div>}
          {awaiting && !pending && payment.status !== "SUCCEEDED" && <>
            {["EXPIRED","FAILED"].includes(payment.status) && <p>QR trước đã hết hạn hoặc không thành công.</p>}
            <CashForm order={order} busy={busy} run={run} />
            {!sessionStorage.getItem("cash:" + order.createdBy + ":" + id) &&
            <Button variant="secondary" disabled={busy || order.totalAmount <= 0} onClick={() => run(async () => {
              qrKey.current ||= newIdempotencyKey();
              await pos.qr(id, qrKey.current);
              qrKey.current = "";
            })}>Tạo mã QR mô phỏng</Button>}
          </>}
          {!pending && payment.status !== "SUCCEEDED" && <Button variant="ghost" disabled={busy} onClick={() => run(() => pos.recover(id))}>Kiểm tra và hoàn tất đơn tiền mặt</Button>}
        </>}
        {editable && hasPermission("sales.order.create") && awaiting && <>
          <Button variant="secondary" disabled={busy || !payment || pending || payment.status === "SUCCEEDED"}
            onClick={() => setReviseId(id)}>Sửa đơn</Button>
          {pending && <p>Hãy hủy QR trước khi sửa đơn.</p>}
          {reviseId === id && <Modal title="Sửa đơn bằng nháp mới" onClose={() => setReviseId(undefined)}>
            <p>Bạn sẽ mất phần hàng đang giữ. Giá và số lượng còn bán có thể thay đổi khi xác nhận lại.</p>
            <Button variant="secondary" onClick={() => setReviseId(undefined)}>Quay lại</Button>
            <Button disabled={busy || !payment || pending || payment.status === "SUCCEEDED"}
              onClick={() => revise(id)}>Đồng ý tạo nháp mới</Button>
          </Modal>}
        </>}
        {editable && order.status === "CANCELLED" && recoveringRevision &&
          hasPermission("sales.order.create") &&
          <Button disabled={busy} onClick={() => revise(id)}>Mở lại nháp mới</Button>}
        {!recoveringRevision && ((draft && editable) || awaiting) && hasPermission("sales.order.cancel") &&
          <CancelOrder key={id} id={id} busy={busy} run={run} />}
        {order.status === "COMPLETED" && <strong role="status">Thanh toán thành công</strong>}
        <Link className="text-link" href={"/invoices/" + id}>{order.status === "COMPLETED" ? "Xem và in biên nhận" : "Chi tiết đơn"}</Link>
        <Link className="text-link" href="/sales">Đơn hàng mới</Link>
      </section>
      {picker && <Picker counts={counts} setMatches={setMatches} mode={picker} close={() => setPicker(undefined)}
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

function CashForm({ order, busy, run }: { order: Order; busy: boolean; run: (action: () => Promise<unknown>) => void }) {
  const storage = "cash:" + order.createdBy + ":" + order.orderId;
  const [saved] = useState(() => sessionStorage.getItem(storage));
  const [cash, setCash] = useState(saved?.split(":")[0] ?? String(order.totalAmount));
  return <form className="stack" onSubmit={event => {
    event.preventDefault();
    void run(async () => {
      const key = saved?.split(":")[1] ?? newIdempotencyKey();
      sessionStorage.setItem(storage, cash + ":" + key);
      try {
        await pos.cash(order.orderId, Number(cash), key);
        sessionStorage.removeItem(storage);
      } catch (err) {
        if (err instanceof ApiRequestError && (err.error.status === 400 || err.error.errorCode === "PAYMENT_PENDING" ||
          (err.error.status === 409 && err.message === "Cash payment was refused"))) sessionStorage.removeItem(storage);
        throw err;
      }
    });
  }}>
    <Field label="Tiền khách đưa (đ)" type="number" required min={order.totalAmount} step="0.01" value={cash} readOnly={!!saved || order.totalAmount === 0} onChange={event => setCash(event.target.value)} />
    <p>Tiền thừa {formatMoney(Math.max(0, Number(cash) - order.totalAmount))}</p>
    {saved && <p role="alert">Chưa rõ kết quả thu tiền. Kiểm tra đơn trước khi thử lại cùng giao dịch.</p>}
    <Button disabled={busy}>{saved ? "Thử lại cùng giao dịch" : "Thu tiền mặt"}</Button>
  </form>;
}

function Picker({ mode, choose, close, counts, setMatches }: {
  counts: ReturnType<typeof useCounts>; setMatches: (ids: string[]) => void;
  mode: "product" | "customer"; choose: (value: string | null) => void; close: () => void }) {
  const [query, setQuery] = useState("");
  const [items, setItems] = useState<(ProductMatch | Customer)[]>();
  const [error, setError] = useState("");
  useEffect(() => {
    let stopped = false;
    const timer = setTimeout(async () => {
      try {
        const result = mode === "product" ? await pos.products(query.trim()) :
          (await customerApi.search({ q: query.trim() || undefined, status: "ACTIVE", size: 30 })).items;
        if (!stopped) {
          setItems(result);
          setMatches(result.flatMap(row => "productId" in row ? [row.productId] : []));
        }
      } catch (err) {
        if (!stopped) setError(errorMessage(err));
      }
    }, 250);
    return () => { stopped = true; clearTimeout(timer); };
  }, [query, mode, setMatches]);
  return <Modal title={mode === "product" ? "Chọn sản phẩm" : "Chọn khách hàng"} onClose={close}>
    <SearchInput placeholder={mode === "product" ? "Tên hoặc mã SKU" : "Tên hoặc số điện thoại"} value={query}
      onChange={value => { setItems(undefined); setError(""); setQuery(value); }} />
    {error && <p role="alert" className="form-error">{error}</p>}
    {mode === "product" && counts.unavailable && <p role="status">Chưa thể kiểm tra trạng thái kho</p>}
    {!items && !error && <p>Đang tìm…</p>}
    <div className="product-picker-list">
      {mode === "customer" && <button onClick={() => choose(null)}>Khách vãng lai</button>}
      {items?.map(item => "productId" in item ?
        <button disabled={counts.data?.get(item.productId)?.isBeingCounted} key={item.productId} onClick={() => choose(item.productId)}>
          <StockNotice state={counts.data?.get(item.productId)} />
          <strong>{item.productName}</strong><span>{item.sku} · {formatMoney(item.sellingPrice)}/{unitLabel(item.unitCode)}</span>
        </button> :
        <button key={item.customerId} onClick={() => choose(item.customerId)}>{item.fullName} · {item.phone}</button>)}
    </div>
    {items?.length === 0 && <EmptyState text="Không tìm thấy kết quả." />}
  </Modal>;
}
