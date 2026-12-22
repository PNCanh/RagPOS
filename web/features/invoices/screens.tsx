"use client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { Badge, Button, EmptyState, Field, PageHeading, SearchInput } from "@/components/ui";
import { customerApi } from "@/features/customers/api";
import { returnApi } from "@/features/returns/api";
import { ReturnForm } from "@/features/returns/screen";
import { orderApi, pos, type Receipt } from "@/features/sales/api";
import { useSession } from "@/features/session/provider";
import { errorMessage } from "@/lib/api";
import { formatMoney } from "@/lib/format";
import { ORDER_STATUS_LABELS, ORDER_STATUS_TONES, type Order, type OrderPage, type OrderStatus } from "@/types/order";
import { RETURN_STATUS_LABELS, REFUND_STATUS_LABELS, type ReturnRequest } from "@/types/return";
import { invoiceApi, type InvoiceHeader } from "./api";
import { PrintableInvoice, type PaperSize } from "./printable-invoice";

function dateTime(value: string) {
  return new Date(value).toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh" });
}

export function InvoicesScreen({ initialStatus }: { initialStatus?: string }) {
  const [status, setStatus] = useState(initialStatus && Object.hasOwn(ORDER_STATUS_LABELS, initialStatus) ? initialStatus : "");
  const [query, setQuery] = useState("");
  const [date, setDate] = useState("");
  const [page, setPage] = useState(0);
  const [result, setResult] = useState<OrderPage>();
  const [error, setError] = useState("");
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let stopped = false;
    const timer = setTimeout(async () => {
      try {
        const start = date ? new Date(date + "T00:00:00+07:00") : null;
        const data = await orderApi.list({
          orderNumber: query.trim() || undefined,
          status: (status || undefined) as OrderStatus | undefined,
          createdFrom: start?.toISOString(),
          createdTo: start ? new Date(start.getTime() + 86400000).toISOString() : undefined,
          page, size: 20,
        });
        if (!stopped) setResult(data);
      } catch (err) {
        if (!stopped) setError(errorMessage(err));
      }
    }, 200);
    return () => { stopped = true; clearTimeout(timer); };
  }, [query, status, date, page, reload]);

  function changePage(next: number) {
    setError("");
    setResult(undefined);
    setPage(next);
    setReload(v => v + 1);
  }

  return <>
    <PageHeading title="Hóa đơn" description="Tra cứu đơn hàng, thanh toán và biên nhận."
      actions={<Button variant="secondary" onClick={() => changePage(page)}>Làm mới</Button>} />
    <section className="panel stack panel-body">
      <div className="row" style={{ flexWrap: "wrap" }}>
        <SearchInput placeholder="Tìm theo mã đơn" value={query} onChange={value => { setQuery(value); changePage(0); }} />
        <Field label="Ngày tạo" type="date" value={date} onChange={e => { setDate(e.target.value); changePage(0); }} />
        <select aria-label="Trạng thái" value={status} onChange={e => { setStatus(e.target.value); changePage(0); }}>
          <option value="">Tất cả trạng thái</option>
          {Object.entries(ORDER_STATUS_LABELS).map(([code, label]) => <option key={code} value={code}>{label}</option>)}
        </select>
        <Button variant="ghost" onClick={() => { setDate(""); setQuery(""); setStatus(""); changePage(0); }}>Xóa bộ lọc</Button>
      </div>
      {error && <p role="alert" className="form-error">{error}</p>}
      {!result && !error && <p>Đang tải hóa đơn…</p>}
      {result && <>
        {result.items.length === 0 ? <EmptyState text="Không có đơn hàng phù hợp." /> :
          <div className="table-scroll"><table>
            <thead><tr><th>Mã đơn</th><th>Ngày tạo</th><th>Tiền hàng</th><th>Giảm giá</th><th>Tổng</th><th>Trạng thái</th><th /></tr></thead>
            <tbody>{result.items.map(order => <tr key={order.orderId}>
              <td><Link className="text-link" href={"/invoices/" + order.orderId}>{order.orderNumber}</Link></td>
              <td>{dateTime(order.createdAt)}</td>
              <td>{formatMoney(order.grossAmount)}</td><td>{formatMoney(order.discountAmount)}</td>
              <td><strong>{formatMoney(order.totalAmount)}</strong></td>
              <td><Badge tone={ORDER_STATUS_TONES[order.status]}>{ORDER_STATUS_LABELS[order.status]}</Badge></td>
              <td><Link className="text-link" href={"/invoices/" + order.orderId}>Chi tiết →</Link></td>
            </tr>)}</tbody>
          </table></div>}
        <div className="row between">
          <Button variant="secondary" disabled={!page} onClick={() => changePage(page - 1)}>Trang trước</Button>
          <span>Trang {page + 1}</span>
          <Button variant="secondary" disabled={!result.hasNext} onClick={() => changePage(page + 1)}>Trang sau</Button>
        </div>
      </>}
    </section>
  </>;
}

export function InvoiceDetailScreen({ id }: { id: string }) {
  const { user, hasPermission, notify } = useSession();
  const canReadReturns = hasPermission("sales.return.create", "sales.return.approve", "inventory.return.receive");
  const [order, setOrder] = useState<Order>();
  const [receipt, setReceipt] = useState<Receipt>();
  const [customer, setCustomer] = useState("");
  const [header, setHeader] = useState<InvoiceHeader>();
  const [paper, setPaper] = useState<PaperSize>("80mm");
  const [returns, setReturns] = useState<ReturnRequest[]>([]);
  const [returning, setReturning] = useState(false);
  const [error, setError] = useState("");
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let stopped = false;
    async function load() {
      const data = await orderApi.get(id);
      if (stopped) return;
      setOrder(data);
      const sold = ["COMPLETED", "PARTIALLY_RETURNED", "RETURN_PROCESSING", "RETURNED"].includes(data.status);
      await Promise.all([
        pos.customer(id).then(async ({ customerId }) => {
          const name = customerId ? (await customerApi.get(customerId)).fullName : "Khách vãng lai";
          if (!stopped) setCustomer(name);
        }).catch(() => { if (!stopped) setCustomer("Không tải được khách hàng"); }),
        sold && pos.receipt(id).then(data => { if (!stopped) setReceipt(data); }),
        sold && invoiceApi.header(data.createdBy).then(data => { if (!stopped) setHeader(data); }).catch(() => undefined),
        sold && canReadReturns && returnApi.list({ orderId: id, size: 100 }).then(data => {
          if (!stopped) setReturns(data.items);
        }),
      ]);
    }
    load().catch(err => { if (!stopped) setError(errorMessage(err)); });
    return () => { stopped = true; };
  }, [id, reload, canReadReturns]);

  return <><div className="stack no-print">
    <div className="row between no-print">
      <Link className="text-link" href="/invoices">← Danh sách hóa đơn</Link>
      <Button variant="secondary" onClick={() => { setError(""); setReload(v => v + 1); }}>Làm mới</Button>
    </div>
    {error && <p className="form-error" role="alert">{error}</p>}
    {!order && !error && <p>Đang tải chi tiết…</p>}
    {order && <>
      <PageHeading title={"Đơn " + order.orderNumber} description={[user?.businessName, dateTime(order.createdAt), ORDER_STATUS_LABELS[order.status]].join(" · ")}
        actions={<div className="row no-print">
          {["DRAFT", "AWAITING_PAYMENT", "PAID_PENDING_STOCK"].includes(order.status) &&
            user?.userId === order.createdBy && hasPermission("sales.order.create") &&
            <Link className="button button-primary" href={"/sales?orderId=" + id}>Tiếp tục đơn</Link>}
          {receipt && <select aria-label="Khổ giấy" value={paper} onChange={e => setPaper(e.target.value as PaperSize)}>
            <option value="80mm">Khổ 80mm</option>
            <option value="a4">Khổ A4</option>
          </select>}
          {receipt && <Button variant="secondary" onClick={() => window.print()}>In / Lưu PDF</Button>}
          {receipt && order.status !== "RETURNED" && hasPermission("sales.return.create") &&
            <Button onClick={() => setReturning(true)}>Trả hàng</Button>}
        </div>} />
      <section className="panel panel-body stack">
        <p>Khách hàng · {customer || "Đang tải…"}</p>
        {order.cancellationReason && <p>Lý do hủy · {order.cancellationReason}</p>}
        <div className="table-scroll"><table>
          <thead><tr><th>Sản phẩm</th><th>Số lượng</th><th>Đơn giá</th><th>Giảm giá</th><th>Thành tiền</th></tr></thead>
          <tbody>{order.items.map(item => <tr key={item.productId}>
            <td>{item.name}<p className="subtle">{item.sku}</p></td>
            <td>{item.quantity} {item.unit}</td><td>{formatMoney(item.unitPrice)}</td>
            <td>{formatMoney(item.discountAmount)}</td><td>{formatMoney(item.grossAmount - item.discountAmount)}</td>
          </tr>)}</tbody>
        </table></div>
        <div className="row between">Tiền hàng <span>{formatMoney(order.grossAmount)}</span></div>
        <div className="row between">Giảm theo dòng <span>{formatMoney(order.lineDiscountAmount)}</span></div>
        <div className="row between">Giảm hóa đơn{order.orderDiscountType === "PERCENT" ? ` (${order.orderDiscountValue}%)` : ""}
          <span>{formatMoney(order.orderDiscountAmount)}</span></div>
        <div className="row between total-line">Tổng đơn <strong>{formatMoney(order.totalAmount)}</strong></div>
        {receipt && <>
          <h2>Biên nhận · {dateTime(receipt.completedAt)}</h2>
          <p>Mã thanh toán · {receipt.paymentId}</p>
          {receipt.cashReceived != null && <>
            <div className="row between">Tiền khách đưa <span>{formatMoney(receipt.cashReceived)}</span></div>
            <div className="row between">Tiền thừa <span>{formatMoney(receipt.cashChange ?? 0)}</span></div>
          </>}
        </>}
      </section>
      {returns.length > 0 && <section className="panel panel-body stack">
        <h2>Trả hàng</h2>
        {returns.map(item => <div className="row between" key={item.returnId}>
          <span>{RETURN_STATUS_LABELS[item.status]} · {item.reason}</span>
          <span>{REFUND_STATUS_LABELS[item.refundStatus]} · {formatMoney(item.refundAmount)}</span>
        </div>)}
        <Link className="text-link no-print" href="/returns">Quản lý trả hàng</Link>
      </section>}
      {returning && <ReturnForm summary={order} onClose={() => setReturning(false)} onCreated={() => {
        setReturning(false);
        notify("Đã gửi yêu cầu trả hàng.");
        setReload(v => v + 1);
      }} />}
    </>}
  </div>
  {order && receipt && <div className="print-only">
    <PrintableInvoice order={order} receipt={receipt} header={header} paper={paper} fallbackStoreName={user?.businessName} />
  </div>}
  </>;
}
