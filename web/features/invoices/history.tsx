"use client";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { useEffect, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Field, Modal, PageHeading, SearchInput } from "@/components/ui";
import { Receipt } from "@/features/sales/checkout";
import { orderApi } from "@/features/sales/api";
import { useSession } from "@/features/session/provider";
import { errorMessage } from "@/lib/api";
import { formatMoney } from "@/lib/format";
import type { PageResult } from "@/types/inventory";
import { ORDER_ACTION_LABELS, ORDER_STATUS_LABELS, type Order, type OrderStatus } from "@/types/order";
import type { OrderDetail } from "@/types/payment";

const PAGE_SIZE = 20;
const CANCELLABLE: OrderStatus[] = ["DRAFT", "AWAITING_PAYMENT"];

function statusTone(status: OrderStatus): "green" | "amber" | "red" | "gray" | "blue" {
  switch (status) {
    case "COMPLETED":
      return "green";
    case "AWAITING_PAYMENT":
    case "PAID_PENDING_STOCK":
      return "amber";
    case "CANCELLED":
      return "red";
    case "DRAFT":
      return "gray";
    default:
      return "blue";
  }
}

function formatDateTime(value: string | null) {
  if (!value) return "—";
  return new Intl.DateTimeFormat("vi-VN", { dateStyle: "short", timeStyle: "short" }).format(new Date(value));
}

function quantity(value: number, scale: number) {
  return new Intl.NumberFormat("vi-VN", { minimumFractionDigits: 0, maximumFractionDigits: scale }).format(value);
}

function describe(details: Record<string, unknown> | null) {
  if (!details) return "";
  const parts: string[] = [];
  if (typeof details.productName === "string") parts.push(String(details.productName));
  if (details.quantity !== undefined) parts.push(`SL ${details.quantity}`);
  if (typeof details.reason === "string") parts.push(`Lý do: ${details.reason}`);
  if (typeof details.method === "string") parts.push(details.method === "CASH" ? "Tiền mặt" : "QR");
  if (typeof details.paymentStatus === "string") parts.push(String(details.paymentStatus));
  if (typeof details.errorCode === "string") parts.push(String(details.errorCode));
  if (details.type !== undefined && details.value !== undefined) parts.push(`${details.type === "PERCENT" ? `${details.value}%` : formatMoney(Number(details.value))}`);
  return parts.join(" · ");
}

/** FR-POS09: every order of the tenant (or of the cashier alone), filtered; `?productId=` comes from the reports page. */
export function InvoicesScreen() {
  const { user, hasPermission } = useSession();
  const params = useSearchParams();
  const readAll = hasPermission("sales.order.read.all");
  const [q, setQ] = useState("");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [status, setStatus] = useState<OrderStatus | "">("");
  const [mineOnly, setMineOnly] = useState(false);
  const [page, setPage] = useState(0);
  const [result, setResult] = useState<PageResult<Order> | null>(null);
  const [error, setError] = useState("");
  const productId = params.get("productId") ?? "";

  useEffect(() => {
    let cancelled = false;
    orderApi
      .list({
        q: q.trim() || undefined,
        from: from || undefined,
        to: to || undefined,
        status: status || undefined,
        createdBy: mineOnly && user ? user.userId : undefined,
        productId: productId || undefined,
        page,
        size: PAGE_SIZE,
      })
      .then((data) => {
        if (cancelled) return;
        setResult(data);
        setError("");
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorMessage(err));
      });
    return () => {
      cancelled = true;
    };
  }, [q, from, to, status, mineOnly, productId, page, user]);

  const filtered = Boolean(q || from || to || status || mineOnly || productId);

  return (
    <>
      <PageHeading
        title="Danh sách hóa đơn"
        description={readAll ? "Toàn bộ đơn hàng của hộ kinh doanh; lọc theo ngày, trạng thái, thu ngân hoặc sản phẩm." : "Các đơn hàng do bạn thực hiện."}
        actions={
          <Link className="button button-primary" href="/sales">
            Tạo đơn hàng
          </Link>
        }
      />
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
      <section className="panel">
        <div className="panel-toolbar">
          <SearchInput
            value={q}
            onChange={(value) => {
              setQ(value);
              setPage(0);
            }}
            placeholder="Tìm theo số hóa đơn, vd. 0001"
          />
          <input aria-label="Từ ngày" type="date" style={{ width: 160 }} value={from} max={to || undefined} onChange={(e) => { setFrom(e.target.value); setPage(0); }} />
          <input aria-label="Đến ngày" type="date" style={{ width: 160 }} value={to} min={from || undefined} onChange={(e) => { setTo(e.target.value); setPage(0); }} />
          <select aria-label="Trạng thái hóa đơn" value={status} onChange={(e) => { setStatus(e.target.value as OrderStatus | ""); setPage(0); }}>
            <option value="">Tất cả trạng thái</option>
            {(Object.keys(ORDER_STATUS_LABELS) as OrderStatus[]).map((value) => (
              <option key={value} value={value}>
                {ORDER_STATUS_LABELS[value]}
              </option>
            ))}
          </select>
          {readAll && (
            <label className="row" style={{ gap: 6 }}>
              <input type="checkbox" checked={mineOnly} onChange={(e) => { setMineOnly(e.target.checked); setPage(0); }} />
              Chỉ đơn của tôi
            </label>
          )}
          {productId && <Badge tone="blue">Lọc theo sản phẩm {productId.slice(0, 8).toUpperCase()}</Badge>}
          {filtered && (
            <Button
              variant="ghost"
              onClick={() => {
                setQ("");
                setFrom("");
                setTo("");
                setStatus("");
                setMineOnly(false);
                setPage(0);
                if (productId) window.history.replaceState(null, "", "/invoices");
              }}
            >
              Xóa bộ lọc
            </Button>
          )}
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Số hóa đơn</th>
                <th>Thời điểm</th>
                <th>Thu ngân</th>
                <th>Sản phẩm</th>
                <th className="right">Tổng tiền</th>
                <th>Trạng thái</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {result?.items.map((order) => (
                <tr key={order.orderId}>
                  <td>
                    <Link className="text-link" href={`/invoices/${order.orderId}`}>
                      {order.orderNumber}
                    </Link>
                  </td>
                  <td>{formatDateTime(order.completedAt ?? order.createdAt)}</td>
                  <td>{order.createdBy === user?.userId ? user?.fullName : order.createdBy.slice(0, 8).toUpperCase()}</td>
                  <td>
                    {order.items.length} dòng
                    <p className="subtle">{order.items.slice(0, 2).map((line) => line.productName).join(", ")}{order.items.length > 2 ? "…" : ""}</p>
                  </td>
                  <td className="right">{formatMoney(order.totalAmount)}</td>
                  <td>
                    <Badge tone={statusTone(order.status)}>{ORDER_STATUS_LABELS[order.status]}</Badge>
                  </td>
                  <td>
                    <Link className="text-link" href={`/invoices/${order.orderId}`}>
                      Chi tiết →
                    </Link>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {result === null ? (
          <p className="muted" style={{ padding: 24 }}>
            Đang tải...
          </p>
        ) : !result.items.length ? (
          <EmptyState text="Không có hóa đơn nào khớp bộ lọc." />
        ) : null}
        {result && result.totalPages > 1 && (
          <div className="pagination">
            <span>
              Trang {result.page + 1}/{result.totalPages} · {result.totalItems} hóa đơn
            </span>
            <span className="row">
              <Button variant="ghost" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
                ← Trước
              </Button>
              <Button variant="ghost" disabled={page + 1 >= result.totalPages} onClick={() => setPage((p) => p + 1)}>
                Sau →
              </Button>
            </span>
          </div>
        )}
      </section>
    </>
  );
}

/** FR-POS09 detail and FR-POS10 cancel. */
export function InvoiceDetailScreen({ id }: { id: string }) {
  const { user, hasPermission, notify } = useSession();
  const [detail, setDetail] = useState<OrderDetail | null>(null);
  const [error, setError] = useState("");
  const [cancelling, setCancelling] = useState(false);

  useEffect(() => {
    let cancelled = false;
    orderApi
      .detail(id)
      .then((data) => {
        if (!cancelled) setDetail(data);
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorMessage(err));
      });
    return () => {
      cancelled = true;
    };
  }, [id]);

  if (error) {
    return (
      <EmptyState
        text={error}
        action={
          <Link className="button button-secondary" href="/invoices">
            Về danh sách hóa đơn
          </Link>
        }
      />
    );
  }
  if (!detail) return <p className="muted">Đang tải hóa đơn...</p>;

  const { order, payment, history } = detail;
  const canCancel = hasPermission("sales.order.cancel") && CANCELLABLE.includes(order.status);
  const settled = order.status === "COMPLETED" || order.status === "PAID_PENDING_STOCK";

  function print() {
    document.body.classList.add("print-receipt");
    const done = () => document.body.classList.remove("print-receipt");
    window.addEventListener("afterprint", done, { once: true });
    window.print();
    setTimeout(done, 2000);
  }

  return (
    <>
      <PageHeading
        title={`Hóa đơn ${order.orderNumber}`}
        description={`${formatDateTime(order.createdAt)} · ${ORDER_STATUS_LABELS[order.status]}`}
        actions={
          <>
            {settled && (
              <Button variant="secondary" onClick={print}>
                In biên nhận
              </Button>
            )}
            {canCancel && (
              <Button variant="danger" onClick={() => setCancelling(true)}>
                Hủy đơn
              </Button>
            )}
          </>
        }
      />
      <Link className="text-link no-print" href="/invoices">
        ← Danh sách hóa đơn
      </Link>
      <section className="panel panel-body">
        <dl className="detail-grid">
          <div>
            <dt>Trạng thái</dt>
            <dd>
              <Badge tone={statusTone(order.status)}>{ORDER_STATUS_LABELS[order.status]}</Badge>
            </dd>
          </div>
          <div>
            <dt>Thu ngân</dt>
            <dd>{order.createdBy === user?.userId ? user?.fullName : order.createdBy.slice(0, 8).toUpperCase()}</dd>
          </div>
          <div>
            <dt>Khách hàng</dt>
            <dd>{order.customerId ? order.customerId.slice(0, 8).toUpperCase() : "Khách vãng lai"}</dd>
          </div>
          <div>
            <dt>Thanh toán</dt>
            <dd>
              {payment
                ? `${payment.method === "CASH" ? "Tiền mặt" : "Chuyển khoản QR"} · ${payment.status}${payment.paidAt ? ` · ${formatDateTime(payment.paidAt)}` : ""}`
                : "Chưa thu tiền"}
            </dd>
          </div>
          {order.status === "CANCELLED" && (
            <div>
              <dt>Lý do hủy</dt>
              <dd>
                {order.cancellationReason} · {formatDateTime(order.cancelledAt)}
              </dd>
            </div>
          )}
          {order.completedAt && (
            <div>
              <dt>Hoàn tất lúc</dt>
              <dd>{formatDateTime(order.completedAt)}</dd>
            </div>
          )}
        </dl>
      </section>
      <section className="panel">
        <div className="panel-heading">
          <h2>Chi tiết sản phẩm</h2>
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Sản phẩm</th>
                <th>SKU</th>
                <th className="right">Đơn giá lúc bán</th>
                <th className="right">Số lượng</th>
                <th className="right">Giảm</th>
                <th className="right">Thành tiền</th>
              </tr>
            </thead>
            <tbody>
              {order.items.map((line) => (
                <tr key={line.orderItemId}>
                  <td>{line.productName}</td>
                  <td>{line.sku}</td>
                  <td className="right">{formatMoney(line.unitPrice)}</td>
                  <td className="right">
                    {quantity(line.quantity, line.quantityScale)} {line.unitCode}
                  </td>
                  <td className="right">{line.lineDiscountAmount ? `−${formatMoney(line.lineDiscountAmount)}` : "—"}</td>
                  <td className="right">{formatMoney(line.lineTotalAmount)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <div className="panel-body summary-lines" style={{ marginLeft: "auto", maxWidth: 450 }}>
          <div className="row between">
            <span>Tiền hàng</span>
            <strong>{formatMoney(order.grossAmount)}</strong>
          </div>
          <div className="row between">
            <span>Giảm giá</span>
            <strong>−{formatMoney(order.discountAmount)}</strong>
          </div>
          <div className="row between total-line">
            <span>{settled ? "Đã thanh toán" : "Phải thu"}</span>
            <strong>{formatMoney(order.totalAmount)}</strong>
          </div>
          {payment?.method === "CASH" && payment.cashReceived !== null && (
            <div className="row between">
              <span className="muted">Khách đưa {formatMoney(payment.cashReceived)} · thừa</span>
              <span>{formatMoney(payment.cashChange ?? 0)}</span>
            </div>
          )}
        </div>
      </section>
      <section className="panel panel-body stack">
        <h2>Lịch sử đơn hàng</h2>
        {history.map((entry) => (
          <div className="history-entry row between" key={entry.historyId}>
            <span>
              <strong>{ORDER_ACTION_LABELS[entry.action] ?? entry.action}</strong>
              {describe(entry.details) && <span className="subtle"> · {describe(entry.details)}</span>}
            </span>
            <span className="subtle">
              {formatDateTime(entry.occurredAt)}
              {entry.actorUserId ? "" : " · hệ thống"}
            </span>
          </div>
        ))}
      </section>
      {settled && (
        <div className="print-only">
          <Receipt order={order} payment={payment} />
        </div>
      )}
      {cancelling && (
        <CancelModal
          order={order}
          onClose={() => setCancelling(false)}
          onCancelled={(updated) => {
            setCancelling(false);
            notify("Đã hủy đơn.");
            orderApi
              .detail(updated.orderId)
              .then(setDetail)
              .catch(() => setDetail((current) => (current ? { ...current, order: updated } : current)));
          }}
        />
      )}
    </>
  );
}

function CancelModal({ order, onClose, onCancelled }: { order: Order; onClose: () => void; onCancelled: (order: Order) => void }) {
  const { notify } = useSession();
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    try {
      onCancelled(await orderApi.cancel(order.orderId, reason.trim()));
    } catch (err) {
      notify(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal title={`Hủy đơn ${order.orderNumber}`} onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        <p className="subtle">
          {order.status === "AWAITING_PAYMENT"
            ? "Hàng đang giữ sẽ được trả lại kho; mã QR đang chờ (nếu có) sẽ bị hủy. Đơn đã thu tiền không hủy được, hãy dùng trả hàng."
            : "Đơn nháp sẽ chuyển sang Đã hủy và vẫn được lưu trong lịch sử."}
        </p>
        <Field label="Lý do hủy" value={reason} onChange={(e) => setReason(e.target.value)} placeholder="Khách đổi ý, nhập sai..." autoFocus required />
        <div className="row">
          <Button variant="danger" disabled={busy || !reason.trim()}>
            Xác nhận hủy
          </Button>
          <Button type="button" variant="secondary" onClick={onClose} disabled={busy}>
            Quay lại
          </Button>
        </div>
      </form>
    </Modal>
  );
}
