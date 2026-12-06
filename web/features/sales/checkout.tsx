"use client";
import { useEffect, useRef, useState } from "react";
import QRCode from "qrcode";
import { Badge, Button, Field, Icon, Modal } from "@/components/ui";
import { useSession } from "@/features/session/provider";
import { errorMessage } from "@/lib/api";
import { formatMoney } from "@/lib/format";
import { ORDER_STATUS_LABELS, type Order } from "@/types/order";
import { MOCK_PROVIDER, type Checkout, type Payment, type PaymentMethod } from "@/types/payment";
import { orderApi, paymentApi } from "./api";

const POLL_MS = 2000;

function formatDateTime(value: string | null) {
  if (!value) return "";
  return new Intl.DateTimeFormat("vi-VN", { dateStyle: "short", timeStyle: "short" }).format(new Date(value));
}

function quantity(value: number, scale: number) {
  return new Intl.NumberFormat("vi-VN", { minimumFractionDigits: 0, maximumFractionDigits: scale }).format(value);
}

/** Round up to the next banknote a customer is likely to hand over. */
function suggestedCash(total: number) {
  const steps = [10000, 20000, 50000, 100000, 200000, 500000];
  const suggestions = new Set<number>([total]);
  for (const step of steps) {
    const rounded = Math.ceil(total / step) * step;
    if (rounded > total) suggestions.add(rounded);
    if (suggestions.size >= 4) break;
  }
  return [...suggestions].sort((a, b) => a - b);
}

/**
 * FR-POS07/08: collect cash or QR for a confirmed order. The modal owns one checkout attempt; the parent gets every
 * order update and learns when the order is paid so it can leave the open tabs.
 */
export function CheckoutModal({
  order,
  onOrder,
  onClose,
}: {
  order: Order;
  onOrder: (order: Order) => void;
  onClose: () => void;
}) {
  const { notify } = useSession();
  const [method, setMethod] = useState<PaymentMethod>("CASH");
  const [cash, setCash] = useState(String(order.totalAmount));
  const [payment, setPayment] = useState<Payment | null>(null);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState("");

  const paid = order.status === "COMPLETED" || order.status === "PAID_PENDING_STOCK";
  const pendingQr = !paid && payment?.status === "PENDING";
  const cashValue = Number(cash);
  const change = Number.isFinite(cashValue) ? cashValue - order.totalAmount : NaN;

  function apply(result: Checkout) {
    onOrder(result.order);
    setPayment(result.payment);
    if (result.payment && (result.payment.status === "FAILED" || result.payment.status === "EXPIRED")) {
      setFailure(
        result.payment.status === "FAILED"
          ? "Khách chưa thanh toán thành công. Chọn lại phương thức để thu tiền."
          : "Mã QR đã hết hạn. Tạo mã mới hoặc thu tiền mặt.",
      );
    }
  }

  async function start(chosen: PaymentMethod) {
    setBusy(true);
    setFailure("");
    try {
      apply(await orderApi.startPayment(order.orderId, chosen, chosen === "CASH" ? cashValue : undefined));
    } catch (err) {
      notify(errorMessage(err));
      orderApi
        .get(order.orderId)
        .then(onOrder)
        .catch(() => undefined);
    } finally {
      setBusy(false);
    }
  }

  // Poll while a QR is pending; Payment also calls Sales back, but the screen must not depend on it.
  useEffect(() => {
    if (!pendingQr) return;
    let cancelled = false;
    const handle = setInterval(() => {
      orderApi
        .paymentStatus(order.orderId)
        .then((result) => {
          if (!cancelled) apply(result);
        })
        .catch(() => undefined);
    }, POLL_MS);
    return () => {
      cancelled = true;
      clearInterval(handle);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pendingQr, order.orderId]);

  async function simulate(success: boolean) {
    if (!payment) return;
    setBusy(true);
    try {
      await (success ? paymentApi.mockConfirm(payment.paymentId) : paymentApi.mockFail(payment.paymentId));
      apply(await orderApi.paymentStatus(order.orderId));
    } catch (err) {
      notify(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  function print() {
    document.body.classList.add("print-receipt");
    const done = () => document.body.classList.remove("print-receipt");
    window.addEventListener("afterprint", done, { once: true });
    window.print();
    setTimeout(done, 2000);
  }

  if (paid) {
    return (
      <Modal title="Thanh toán thành công" onClose={onClose}>
        <div className="stack">
          <div className="row">
            <Badge tone={order.status === "COMPLETED" ? "green" : "amber"}>{ORDER_STATUS_LABELS[order.status]}</Badge>
            {order.status === "PAID_PENDING_STOCK" && (
              <span className="subtle">Đã thu tiền; kho đang tạm gián đoạn, hệ thống sẽ tự trừ kho khi kho hoạt động lại.</span>
            )}
          </div>
          <Receipt order={order} payment={payment} />
          <div className="row">
            <Button onClick={print}>
              <Icon name="receipt" size={16} />
              In biên nhận
            </Button>
            <Button variant="secondary" onClick={onClose}>
              Đóng
            </Button>
          </div>
        </div>
      </Modal>
    );
  }

  if (pendingQr && payment) {
    return (
      <Modal title={`Quét QR để thanh toán ${formatMoney(payment.amount)}`} onClose={onClose}>
        <div className="stack qr-panel">
          <QrImage payload={payment.qrPayload ?? ""} />
          <p className="subtle">Khách quét mã bằng ứng dụng ngân hàng. Màn hình tự cập nhật khi ngân hàng báo kết quả.</p>
          {payment.expiresAt && <QrCountdown expiresAt={payment.expiresAt} />}
          <details>
            <summary className="subtle">Nội dung mã (VietQR)</summary>
            <code className="qr-payload">{payment.qrPayload}</code>
          </details>
          {payment.providerName === MOCK_PROVIDER && (
            <div className="mock-box">
              <strong>Giả lập cổng thanh toán (chỉ bản demo)</strong>
              <div className="row">
                <Button onClick={() => simulate(true)} disabled={busy}>
                  Khách đã thanh toán
                </Button>
                <Button variant="danger" onClick={() => simulate(false)} disabled={busy}>
                  Thanh toán thất bại
                </Button>
              </div>
            </div>
          )}
          <Button variant="secondary" onClick={onClose} disabled={busy}>
            Để sau
          </Button>
        </div>
      </Modal>
    );
  }

  return (
    <Modal title={`Thu tiền đơn ${order.orderNumber}`} onClose={onClose}>
      <div className="stack">
        <div className="row between total-line">
          <strong>Phải thu</strong>
          <strong>{formatMoney(order.totalAmount)}</strong>
        </div>
        {failure && (
          <p className="form-error" role="alert">
            {failure}
          </p>
        )}
        <div className="method-tabs" role="tablist" aria-label="Phương thức thanh toán">
          <button role="tab" aria-selected={method === "CASH"} className={method === "CASH" ? "active" : ""} onClick={() => setMethod("CASH")}>
            <Icon name="money" size={16} />
            Tiền mặt
          </button>
          <button role="tab" aria-selected={method === "QR"} className={method === "QR" ? "active" : ""} onClick={() => setMethod("QR")}>
            <Icon name="payment" size={16} />
            Chuyển khoản QR
          </button>
        </div>
        {method === "CASH" ? (
          <form
            className="stack"
            onSubmit={(event) => {
              event.preventDefault();
              start("CASH");
            }}
          >
            <Field
              label="Tiền khách đưa"
              type="number"
              inputMode="numeric"
              min={0}
              step={1000}
              value={cash}
              onChange={(e) => setCash(e.target.value)}
              autoFocus
            />
            <div className="row wrap">
              {suggestedCash(order.totalAmount).map((amount) => (
                <Button key={amount} type="button" variant="ghost" onClick={() => setCash(String(amount))}>
                  {formatMoney(amount)}
                </Button>
              ))}
            </div>
            <div className="row between">
              <span className="muted">Tiền thừa trả khách</span>
              <strong className={change < 0 ? "text-danger" : ""}>
                {Number.isFinite(change) ? (change < 0 ? `Thiếu ${formatMoney(-change)}` : formatMoney(change)) : "—"}
              </strong>
            </div>
            <Button className="button-full" disabled={busy || !Number.isFinite(change) || change < 0}>
              <Icon name="payment" />
              Xác nhận đã thu {formatMoney(order.totalAmount)}
            </Button>
          </form>
        ) : (
          <div className="stack">
            <p className="subtle">Tạo mã VietQR cho đúng số tiền của đơn; mã có hiệu lực trong vài phút và chỉ dùng cho đơn này.</p>
            <Button className="button-full" disabled={busy} onClick={() => start("QR")}>
              <Icon name="payment" />
              Tạo mã QR
            </Button>
          </div>
        )}
      </div>
    </Modal>
  );
}

function QrImage({ payload }: { payload: string }) {
  const ref = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    if (ref.current && payload) {
      QRCode.toCanvas(ref.current, payload, { width: 240, margin: 1, errorCorrectionLevel: "M" }).catch(() => undefined);
    }
  }, [payload]);
  return <canvas ref={ref} className="qr-image" role="img" aria-label="Mã QR thanh toán" />;
}

function QrCountdown({ expiresAt }: { expiresAt: string }) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const handle = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(handle);
  }, []);
  const left = Math.max(0, Math.floor((new Date(expiresAt).getTime() - now) / 1000));
  const minutes = String(Math.floor(left / 60)).padStart(2, "0");
  const seconds = String(left % 60).padStart(2, "0");
  return <Badge tone={left < 60 ? "red" : "blue"}>{left === 0 ? "Mã đã hết hạn" : `Mã còn hiệu lực ${minutes}:${seconds}`}</Badge>;
}

/** Printable receipt; `.receipt` is the only thing left visible while `body.print-receipt` is set. */
export function Receipt({ order, payment }: { order: Order; payment: Payment | null }) {
  const { user } = useSession();
  const business = user?.tenant?.businessName ?? user?.businessName ?? "RagPOS";
  return (
    <div className="receipt">
      <div className="receipt-head">
        <strong>{business}</strong>
        {user?.tenant?.address && <span>{user.tenant.address}</span>}
        {user?.tenant?.phone && <span>ĐT: {user.tenant.phone}</span>}
      </div>
      <h3>BIÊN NHẬN THANH TOÁN</h3>
      <div className="receipt-meta">
        <span>Số: {order.orderNumber}</span>
        <span>Ngày: {formatDateTime(order.paidAt ?? order.completedAt ?? order.updatedAt)}</span>
        <span>Thu ngân: {user?.fullName ?? ""}</span>
      </div>
      <table className="receipt-lines">
        <thead>
          <tr>
            <th>Mặt hàng</th>
            <th className="right">SL</th>
            <th className="right">Thành tiền</th>
          </tr>
        </thead>
        <tbody>
          {order.items.map((line) => (
            <tr key={line.orderItemId}>
              <td>
                {line.productName}
                <small>
                  {formatMoney(line.unitPrice)}/{line.unitCode}
                  {line.lineDiscountAmount > 0 ? ` · giảm ${formatMoney(line.lineDiscountAmount)}` : ""}
                </small>
              </td>
              <td className="right">{quantity(line.quantity, line.quantityScale)}</td>
              <td className="right">{formatMoney(line.lineTotalAmount)}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <div className="receipt-totals">
        <div className="row between">
          <span>Tiền hàng</span>
          <span>{formatMoney(order.grossAmount)}</span>
        </div>
        {order.discountAmount > 0 && (
          <div className="row between">
            <span>Giảm giá</span>
            <span>−{formatMoney(order.discountAmount)}</span>
          </div>
        )}
        <div className="row between receipt-grand">
          <strong>Tổng thanh toán</strong>
          <strong>{formatMoney(order.totalAmount)}</strong>
        </div>
        {payment && (
          <>
            <div className="row between">
              <span>Hình thức</span>
              <span>{payment.method === "CASH" ? "Tiền mặt" : "Chuyển khoản QR"}</span>
            </div>
            {payment.method === "CASH" && payment.cashReceived !== null && (
              <>
                <div className="row between">
                  <span>Khách đưa</span>
                  <span>{formatMoney(payment.cashReceived)}</span>
                </div>
                <div className="row between">
                  <span>Tiền thừa</span>
                  <span>{formatMoney(payment.cashChange ?? 0)}</span>
                </div>
              </>
            )}
          </>
        )}
      </div>
      <p className="receipt-foot">Cảm ơn quý khách. Hẹn gặp lại!</p>
    </div>
  );
}
