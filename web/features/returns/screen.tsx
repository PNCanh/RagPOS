"use client";
import Link from "next/link";
import { useCallback, useEffect, useRef, useState, type FormEvent } from "react";
import { Badge, Button, EmptyState, Field, Modal, PageHeading, SearchInput } from "@/components/ui";
import { PendingReceipts, ReturnReceiveDrawer } from "@/features/inventory/return-receive-drawer";
import { returnApi } from "@/features/returns/api";
import { orderApi } from "@/features/sales/api";
import { useSession } from "@/features/session/provider";
import { errorMessage, fieldErrors, newIdempotencyKey } from "@/lib/api";
import { formatMoney } from "@/lib/format";

import { ORDER_STATUS_LABELS, type Order, type OrderStatus, type OrderSummary } from "@/types/order";
import {
  REFUND_METHOD_LABELS,
  REFUND_STATUS_LABELS,
  RETURN_STATUS_LABELS,
  STOCK_RETURN_STATUS_LABELS,
  type RefundMethod,
  type RefundStatus,
  type ReturnPage,
  type ReturnRequest,
  type ReturnStatus,
  type StockReturnStatus,
} from "@/types/return";

const PAGE_SIZE = 20;
/** order-service does not expose the quantity scale of an order line. */
const ORDER_QUANTITY_SCALE = 3;
const RETURNABLE: OrderStatus[] = ["COMPLETED", "RETURN_PROCESSING", "PARTIALLY_RETURNED"];

function formatDateTime(value: string | null) {
  if (!value) return "—";
  return new Intl.DateTimeFormat("vi-VN", { dateStyle: "short", timeStyle: "short" }).format(new Date(value));
}

function quantity(value: number, scale: number) {
  return new Intl.NumberFormat("vi-VN", { minimumFractionDigits: 0, maximumFractionDigits: scale }).format(value);
}

function statusTone(status: ReturnStatus): "green" | "amber" | "red" | "gray" | "blue" {
  switch (status) {
    case "COMPLETED":
      return "green";
    case "REQUESTED":
      return "amber";
    case "REJECTED":
      return "red";
    default:
      return "blue";
  }
}

function refundTone(status: RefundStatus): "green" | "amber" | "red" | "gray" {
  return status === "SUCCEEDED" ? "green" : status === "PENDING" ? "amber" : status === "FAILED" ? "red" : "gray";
}

function stockTone(status: StockReturnStatus): "green" | "amber" | "gray" {
  return status === "RECEIVED" ? "green" : status === "PARTIAL" ? "amber" : "gray";
}

/** One Idempotency-Key per user action: the same key is reused while the request body is unchanged (retry). */
function useIdempotencyKey() {
  const ref = useRef<{ fingerprint: string; key: string } | null>(null);
  return (fingerprint: string) => {
    if (!ref.current || ref.current.fingerprint !== fingerprint) {
      ref.current = { fingerprint, key: newIdempotencyKey() };
    }
    return ref.current.key;
  };
}

/** FR-POS11 / FR-INV10: file a return against a sold order, decide it, refund it and receive the goods back. */
export function ReturnsScreen() {
  const { user, hasPermission, notify } = useSession();
  const canCreate = hasPermission("sales.return.create");
  const canApprove = hasPermission("sales.return.approve");
  const canReceive = hasPermission("inventory.return.receive");
  const [status, setStatus] = useState<ReturnStatus | "">("");
  const [page, setPage] = useState(0);
  const [result, setResult] = useState<ReturnPage | null>(null);
  const [error, setError] = useState("");
  const [selectedOrder, setSelectedOrder] = useState<OrderSummary | null>(null);
  const [deciding, setDeciding] = useState<{ request: ReturnRequest; mode: "approve" | "reject" } | null>(null);
  const [receiving, setReceiving] = useState<ReturnRequest | null>(null);
  const [receiveDirty, setReceiveDirty] = useState(false);
  const [viewing, setViewing] = useState<ReturnRequest | null>(null);
  const [retrying, setRetrying] = useState<string | null>(null);
  const [reloadKey, setReloadKey] = useState(0);
  const reload = useCallback(() => setReloadKey((k) => k + 1), []);

  useEffect(() => {
    let cancelled = false;
    returnApi
      .list({ status, page, size: PAGE_SIZE })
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
  }, [status, page, reloadKey]);

  async function retryRefund(returnId: string) {
    setRetrying(returnId);
    setError("");
    try {
      const updated = await returnApi.retryRefund(returnId);
      replace(updated);
      if (updated.refundStatus === "FAILED") {
        setError("Hoàn tiền vẫn thất bại. Kiểm tra giao dịch gốc trước khi thử lại. " + (updated.refundErrorCode ?? ""));
      } else {
        notify(REFUND_STATUS_LABELS[updated.refundStatus]);
      }
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setRetrying(null);
    }
  }

  function replace(updated: ReturnRequest) {
    setResult((current) =>
      current ? { ...current, items: current.items.map((r) => (r.returnId === updated.returnId ? updated : r)) } : current,
    );
    setViewing((current) => (current && current.returnId === updated.returnId ? updated : current));
  }

  return (
    <>
      {canReceive && user?.tenantId && !receiving && <PendingReceipts ctx={{tenantId:user.tenantId,userId:user.userId,refresh:reload}}/>}
      <PageHeading
        title="Trả hàng và hoàn tiền"
        description="Lập yêu cầu trên đơn đã hoàn tất; hoàn tiền và nhận hàng về kho được theo dõi riêng."
      />
      {canCreate && <OrderLookup onSelect={setSelectedOrder} />}
      <section className="panel">
        <div className="panel-heading">
          <h2>Yêu cầu trả hàng</h2>
          <div className="row">
            <select
              aria-label="Trạng thái"
              value={status}
              onChange={(e) => {
                setStatus(e.target.value as ReturnStatus | "");
                setPage(0);
              }}
            >
              <option value="">Mọi trạng thái</option>
              {(Object.keys(RETURN_STATUS_LABELS) as ReturnStatus[]).map((s) => (
                <option key={s} value={s}>
                  {RETURN_STATUS_LABELS[s]}
                </option>
              ))}
            </select>
            {result && <Badge tone="gray">{result.totalElements}</Badge>}
          </div>
        </div>
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        {!result ? (
          <p className="muted">Đang tải...</p>
        ) : result.items.length ? (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Ngày</th>
                  <th>Đơn gốc</th>
                  <th>Hàng trả</th>
                  <th>Lý do</th>
                  <th>Tiền hoàn</th>
                  <th>Trạng thái</th>
                  <th>Hoàn tiền</th>
                  <th>Nhận hàng</th>
                  <th>Thao tác</th>
                </tr>
              </thead>
              <tbody>
                {result.items.map((request) => (
                  <tr key={request.returnId}>
                    <td>{formatDateTime(request.createdAt)}</td>
                    <td>
                      <Link className="text-link" href={`/invoices/${request.orderId}`}>
                        {request.orderNumber}
                      </Link>
                    </td>
                    <td>
                      {request.items.map((item) => (
                        <div key={item.returnItemId}>
                          {item.productName} ×{" "}
                          {quantity(request.status === "REQUESTED" ? item.requestedQuantity : item.approvedQuantity, item.quantityScale)}
                        </div>
                      ))}
                    </td>
                    <td>{request.reason}</td>
                    <td>{formatMoney(request.refundAmount)}</td>
                    <td>
                      <Badge tone={statusTone(request.status)}>{RETURN_STATUS_LABELS[request.status]}</Badge>
                    </td>
                    <td>
                      {request.status === "REQUESTED" || request.status === "REJECTED" ? (
                        <span className="muted">—</span>
                      ) : (
                        <Badge tone={refundTone(request.refundStatus)}>{REFUND_STATUS_LABELS[request.refundStatus]}</Badge>
                      )}
                    </td>
                    <td>
                      {request.status === "REQUESTED" || request.status === "REJECTED" ? (
                        <span className="muted">—</span>
                      ) : (
                        <Badge tone={stockTone(request.stockReturnStatus)}>{STOCK_RETURN_STATUS_LABELS[request.stockReturnStatus]}</Badge>
                      )}
                    </td>
                    <td>
                      <div className="table-actions">
                        <button onClick={() => setViewing(request)}>Chi tiết</button>
                        {canApprove && request.status === "REQUESTED" && (
                          <>
                            <button onClick={() => setDeciding({ request, mode: "approve" })}>Duyệt</button>
                            <button onClick={() => setDeciding({ request, mode: "reject" })}>Từ chối</button>
                          </>
                        )}
                        {canApprove && request.status === "APPROVED" && request.refundStatus === "FAILED" && (
                          <button disabled={retrying !== null} onClick={() => retryRefund(request.returnId)}>
                            {retrying === request.returnId ? "Đang gửi…" : "Thử lại hoàn tiền"}
                          </button>
                        )}
                        {canReceive && request.canReceiveStock && <button onClick={() => setReceiving(request)}>Nhận hàng trả</button>}
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <EmptyState text="Chưa có yêu cầu trả hàng." />
        )}
        {result && result.totalPages > 1 && (
          <div className="row between panel-body">
            <Button variant="secondary" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
              Trang trước
            </Button>
            <span className="muted">
              Trang {result.page + 1} / {result.totalPages}
            </span>
            <Button variant="secondary" disabled={page + 1 >= result.totalPages} onClick={() => setPage((p) => p + 1)}>
              Trang sau
            </Button>
          </div>
        )}
      </section>
      {selectedOrder && (
        <ReturnForm
          summary={selectedOrder}
          onClose={() => setSelectedOrder(null)}
          onCreated={() => {
            setSelectedOrder(null);
            setStatus("");
            setPage(0);
            reload();
            notify("Đã gửi yêu cầu trả hàng, chờ duyệt.");
          }}
        />
      )}
      {deciding && (
        <DecisionModal
          request={deciding.request}
          mode={deciding.mode}
          onClose={() => setDeciding(null)}
          onDecided={(updated) => {
            setDeciding(null);
            replace(updated);
            notify(
              updated.status === "REJECTED"
                ? "Đã từ chối yêu cầu trả hàng."
                : updated.refundStatus === "SUCCEEDED"
                  ? `Đã duyệt và hoàn ${formatMoney(updated.refundAmount)}. Kho sẽ nhận hàng về.`
                  : "Đã duyệt; hoàn tiền đang được xử lý.",
            );
          }}
        />
      )}
      {receiving && canReceive && user?.tenantId && (
        <Modal title={"Nhận hàng trả · "+receiving.orderNumber} wide
          onClose={()=>{if(!receiveDirty || window.confirm("Đóng phiếu? Nội dung chưa gửi sẽ mất.")){setReceiveDirty(false);setReceiving(null);}}}>
          <ReturnReceiveDrawer onDirtyChange={setReceiveDirty} returnId={receiving.returnId} ctx={{tenantId:user.tenantId,userId:user.userId,refresh:()=>{
            setReceiveDirty(false);
            setReceiving(null);
            notify("Kho đã ghi nhận phiếu. Đang đồng bộ với Sales.");
            reload();
            window.setTimeout(reload,2500);
          }}}/>
        </Modal>
      )}
      {viewing && <ReturnDetailModal request={viewing} onClose={() => setViewing(null)} />}
    </>
  );
}

/** Finds a sold order by its number (or part of it) to file a return against. */
function OrderLookup({ onSelect }: { onSelect: (order: OrderSummary) => void }) {
  const [q, setQ] = useState("");
  const [orders, setOrders] = useState<OrderSummary[]>([]);
  const [error, setError] = useState("");

  useEffect(() => {
    const text = q.trim();
    if (!text) return;
    let cancelled = false;
    const timer = setTimeout(() => {
      orderApi
        .list({ orderNumber: text, size: 10 })
        .then((data) => {
          if (cancelled) return;
          setOrders(data.items.filter((o) => RETURNABLE.includes(o.status)));
          setError("");
        })
        .catch((err: unknown) => {
          if (!cancelled) setError(errorMessage(err));
        });
    }, 250);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [q]);

  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>Tra cứu đơn gốc</h2>
      </div>
      <div className="panel-body">
        <SearchInput
          value={q}
          onChange={(value) => {
            setQ(value);
            if (!value.trim()) setOrders([]);
          }}
          placeholder="Nhập đầu mã hóa đơn (HD-...)..."
        />
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        {q.trim() && (
          <div className="product-picker-list">
            {orders.map((order) => (
              <button key={order.orderId} onClick={() => onSelect(order)}>
                <span>
                  <strong>{order.orderNumber}</strong>
                  <small className="muted" style={{ display: "block" }}>
                    {formatDateTime(order.createdAt)} · {ORDER_STATUS_LABELS[order.status]}
                  </small>
                </span>
                <strong>{formatMoney(order.totalAmount)}</strong>
              </button>
            ))}
            {!orders.length && !error && <EmptyState text="Không có đơn đã hoàn tất khớp mã này." />}
          </div>
        )}
      </div>
    </section>
  );
}

/** Lines of the order with what is still returnable; the server is the judge, the form only helps. */
export function ReturnForm({ summary, onClose, onCreated }: { summary: OrderSummary; onClose: () => void; onCreated: (request: ReturnRequest) => void }) {
  const [order, setOrder] = useState<Order | null>(null);
  const keyFor = useIdempotencyKey();
  const [claimed, setClaimed] = useState<Record<string, number> | null>(null);
  const [quantities, setQuantities] = useState<Record<string, string>>({});
  const [reason, setReason] = useState("");
  const [refundMethod, setRefundMethod] = useState<RefundMethod>("CASH");
  const [error, setError] = useState("");
  const [lineErrors, setLineErrors] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let cancelled = false;
    orderApi
      .get(summary.orderId)
      .then((data) => {
        if (!cancelled) setOrder(data);
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorMessage(err));
      });
    return () => {
      cancelled = true;
    };
  }, [summary.orderId]);

  useEffect(() => {
    let cancelled = false;
    returnApi
      .list({ orderId: summary.orderId, size: 100 })
      .then((data) => {
        if (cancelled) return;
        const totals: Record<string, number> = {};
        for (const request of data.items) {
          if (request.status === "REJECTED") continue;
          for (const item of request.items) {
            totals[item.orderItemId] =
              (totals[item.orderItemId] ?? 0) + (request.status === "REQUESTED" ? item.requestedQuantity : item.approvedQuantity);
          }
        }
        setClaimed(totals);
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorMessage(err));
      });
    return () => {
      cancelled = true;
    };
  }, [summary.orderId]);

  const items = order?.items ?? [];
  // Guard against an older order-service that does not return orderItemId on the order lines.
  const missingItemIds = items.some((item) => !item.orderItemId);

  function remaining(orderItemId: string, sold: number) {
    return Math.max(0, sold - (claimed?.[orderItemId] ?? 0));
  }

  const lines = items
    .map((item) => ({ orderItemId: item.orderItemId ?? "", quantity: Number(quantities[item.orderItemId ?? ""] ?? 0) }))
    .filter((line) => line.quantity > 0 && line.orderItemId);
  const expected = items.reduce((sum, item) => {
    const qty = Number(quantities[item.orderItemId ?? ""] ?? 0);
    return qty > 0 && item.quantity > 0 ? sum + (item.totalAmount * qty) / item.quantity : sum;
  }, 0);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!lines.length) {
      setError("Chọn ít nhất một dòng hàng để trả.");
      return;
    }
    setBusy(true);
    setError("");
    setLineErrors({});
    try {
      const text = reason.trim();
      onCreated(await returnApi.create(summary.orderId, text, lines, refundMethod,
        keyFor(JSON.stringify({ o: summary.orderId, text, lines, refundMethod }))));
    } catch (err) {
      setError(errorMessage(err));
      setLineErrors(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal title={`Trả hàng · ${summary.orderNumber}`} onClose={onClose} wide>
      <form className="stack" onSubmit={submit}>
        {missingItemIds && (
          <p role="alert" className="form-error">
            Máy chủ chưa trả mã dòng hàng (orderItemId) của đơn này nên chưa thể lập yêu cầu trả hàng từ màn hình.
          </p>
        )}
        {(claimed === null || order === null) && !error && <p className="muted">Đang kiểm tra các yêu cầu trước...</p>}
        {items.map((item) => {
          const itemId = item.orderItemId ?? item.productId;
          const left = remaining(itemId, item.quantity);
          return (
            <div className="row between" key={itemId}>
              <div>
                <strong>{item.name}</strong>
                <p className="subtle">
                  Đã bán {quantity(item.quantity, ORDER_QUANTITY_SCALE)} {item.unit} · còn được trả {quantity(left, ORDER_QUANTITY_SCALE)} ·{" "}
                  {formatMoney(item.totalAmount)}
                </p>
                {lineErrors[itemId] && (
                  <p role="alert" className="form-error">
                    {lineErrors[itemId]}
                  </p>
                )}
              </div>
              <input
                aria-label={`Số lượng trả ${item.name}`}
                type="number"
                min="0"
                max={left}
                step={1 / 10 ** ORDER_QUANTITY_SCALE}
                value={quantities[itemId] ?? ""}
                placeholder="0"
                disabled={left <= 0 || claimed === null || !item.orderItemId}
                onChange={(e) => setQuantities((values) => ({ ...values, [itemId]: e.target.value }))}
                style={{ width: 110 }}
              />
            </div>
          );
        })}
        <Field label="Lý do trả hàng" value={reason} onChange={(e) => setReason(e.target.value)} placeholder="Hàng lỗi, khách đổi ý..." required />
        <div className="field">
          <span className="section-label">HOÀN TIỀN BẰNG</span>
          <div className="report-filter-pills method-pills" role="radiogroup" aria-label="Phương thức hoàn tiền">
            {(Object.keys(REFUND_METHOD_LABELS) as RefundMethod[]).map((method) => (
              <button key={method} type="button" role="radio" aria-checked={refundMethod === method}
                className={refundMethod === method ? "selected" : ""} onClick={() => setRefundMethod(method)}>
                {REFUND_METHOD_LABELS[method]}
              </button>
            ))}
          </div>
        </div>
        <div className="row between">
          <span>Tiền hoàn dự kiến (theo tỷ lệ dòng hàng sau giảm giá)</span>
          <strong>{formatMoney(Math.round(expected))}</strong>
        </div>
        <p className="form-note">Quản lý duyệt số lượng và tiền hoàn; sau đó hoàn tiền và nhận hàng về kho được theo dõi riêng.</p>
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose} disabled={busy}>
            Hủy
          </Button>
          <Button disabled={busy || !lines.length || !reason.trim()}>Gửi yêu cầu trả hàng</Button>
        </div>
      </form>
    </Modal>
  );
}

/** Approve (with the quantities to accept) or reject with a reason; only `sales.return.approve` sees it. */
function DecisionModal({
  request,
  mode,
  onClose,
  onDecided,
}: {
  request: ReturnRequest;
  mode: "approve" | "reject";
  onClose: () => void;
  onDecided: (request: ReturnRequest) => void;
}) {
  const [quantities, setQuantities] = useState<Record<string, string>>(() =>
    Object.fromEntries(request.items.map((item) => [item.orderItemId, String(item.requestedQuantity)])),
  );
  const [note, setNote] = useState("");
  const [error, setError] = useState("");
  const [lineErrors, setLineErrors] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  const approvedAmount = request.items.reduce((sum, item) => {
    const qty = Number(quantities[item.orderItemId] ?? 0);
    return qty > 0 ? sum + item.unitPrice * qty : sum;
  }, 0);
  const nothing = request.items.every((item) => Number(quantities[item.orderItemId] ?? 0) <= 0);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    setError("");
    setLineErrors({});
    try {
      if (mode === "reject") {
        onDecided(await returnApi.reject(request.returnId, note.trim()));
      } else {
        const items = request.items.map((item) => ({ orderItemId: item.orderItemId, quantity: Number(quantities[item.orderItemId] ?? 0) }));
        onDecided(await returnApi.approve(request.returnId, items, note.trim() || undefined));
      }
    } catch (err) {
      setError(errorMessage(err));
      setLineErrors(fieldErrors(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal title={`${mode === "approve" ? "Duyệt" : "Từ chối"} trả hàng · ${request.orderNumber}`} onClose={onClose} wide={mode === "approve"}>
      <form className="stack" onSubmit={submit}>
        <p className="subtle">Lý do của khách: {request.reason}</p>
        {mode === "approve" &&
          request.items.map((item) => (
            <div className="row between" key={item.returnItemId}>
              <div>
                <strong>{item.productName}</strong>
                <p className="subtle">
                  Yêu cầu trả {quantity(item.requestedQuantity, item.quantityScale)} {item.unitCode} · đã bán{" "}
                  {quantity(item.soldQuantity, item.quantityScale)}
                </p>
                {lineErrors[item.orderItemId] && (
                  <p role="alert" className="form-error">
                    {lineErrors[item.orderItemId]}
                  </p>
                )}
              </div>
              <input
                aria-label={`Số lượng duyệt ${item.productName}`}
                type="number"
                min="0"
                max={item.requestedQuantity}
                step={item.quantityScale > 0 ? 1 / 10 ** item.quantityScale : 1}
                value={quantities[item.orderItemId] ?? ""}
                onChange={(e) => setQuantities((values) => ({ ...values, [item.orderItemId]: e.target.value }))}
                style={{ width: 110 }}
              />
            </div>
          ))}
        {mode === "approve" && (
          <div className="row between">
            <span>Tiền hoàn ước tính (trước phân bổ giảm giá)</span>
            <strong>{formatMoney(Math.round(approvedAmount))}</strong>
          </div>
        )}
        <Field
          label={mode === "approve" ? "Ghi chú (không bắt buộc)" : "Lý do từ chối"}
          value={note}
          onChange={(e) => setNote(e.target.value)}
          placeholder={mode === "approve" ? "Ví dụ: 1 ly đã dùng, không nhận lại" : "Hàng đã qua hạn đổi trả..."}
          required={mode === "reject"}
        />
        <p className="form-note">
          {mode === "approve"
            ? "Duyệt sẽ hoàn tiền ngay qua giao dịch gốc bằng tiền mặt và chờ kho nhận hàng về."
            : "Yêu cầu bị từ chối sẽ giải phóng số lượng để khách có thể gửi yêu cầu khác."}
        </p>
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose} disabled={busy}>
            Quay lại
          </Button>
          <Button variant={mode === "approve" ? "primary" : "danger"} disabled={busy || (mode === "approve" ? nothing : !note.trim())}>
            {mode === "approve" ? "Duyệt và hoàn tiền" : "Từ chối"}
          </Button>
        </div>
      </form>
    </Modal>
  );
}

function ReturnDetailModal({ request, onClose }: { request: ReturnRequest; onClose: () => void }) {
  const decided = request.status !== "REQUESTED";
  return (
    <Modal title={`Trả hàng · ${request.orderNumber}`} onClose={onClose} wide>
      {request.incidents?.map(incident=><p key={incident.incidentId} role="alert">
        Kho báo sai sót · Phiếu {incident.receiptId.slice(0,8)} · {incident.description} · {formatDateTime(incident.reportedAt)}
      </p>)}
      <div className="stack">
        <div className="row">
          <Badge tone={statusTone(request.status)}>{RETURN_STATUS_LABELS[request.status]}</Badge>
          {decided && request.status !== "REJECTED" && (
            <>
              <Badge tone={refundTone(request.refundStatus)}>Tiền: {REFUND_STATUS_LABELS[request.refundStatus]}</Badge>
              <Badge tone={stockTone(request.stockReturnStatus)}>Kho: {STOCK_RETURN_STATUS_LABELS[request.stockReturnStatus]}</Badge>
            </>
          )}
        </div>
        <dl className="detail-grid">
          <div>
            <dt>Đơn gốc</dt>
            <dd>
              <Link className="text-link" href={`/invoices/${request.orderId}`}>
                {request.orderNumber}
              </Link>
            </dd>
          </div>
          <div>
            <dt>Lý do</dt>
            <dd>{request.reason}</dd>
          </div>
          <div>
            <dt>Tạo lúc</dt>
            <dd>{formatDateTime(request.createdAt)}</dd>
          </div>
          <div>
            <dt>{decided ? "Quyết định lúc" : "Tiền hoàn dự kiến"}</dt>
            <dd>{decided ? formatDateTime(request.decidedAt) : formatMoney(request.refundAmount)}</dd>
          </div>
          {decided && (
            <div>
              <dt>Tiền hoàn</dt>
              <dd>{formatMoney(request.refundAmount)}</dd>
            </div>
          )}
          <div>
            <dt>Hoàn bằng</dt>
            <dd>{REFUND_METHOD_LABELS[request.refundMethod] ?? REFUND_METHOD_LABELS.CASH}</dd>
          </div>
          {request.decisionReason && (
            <div>
              <dt>Ghi chú duyệt</dt>
              <dd>{request.decisionReason}</dd>
            </div>
          )}
        </dl>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Sản phẩm</th>
                <th>Đã bán</th>
                <th>Yêu cầu</th>
                <th>Duyệt</th>
                <th>Tiền hoàn</th>
                <th>Đã nhận về</th>
              </tr>
            </thead>
            <tbody>
              {request.items.map((item) => (
                <tr key={item.returnItemId}>
                  <td>
                    {item.productName}
                    <small className="muted" style={{ display: "block" }}>
                      {item.sku}
                    </small>
                  </td>
                  <td>{quantity(item.soldQuantity, item.quantityScale)}</td>
                  <td>{quantity(item.requestedQuantity, item.quantityScale)}</td>
                  <td>{decided ? quantity(item.approvedQuantity, item.quantityScale) : "—"}</td>
                  <td>{decided ? formatMoney(item.approvedRefundAmount) : "—"}</td>
                  <td>{decided && request.status !== "REJECTED" ? quantity(item.receivedQuantity, item.quantityScale) : "—"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose}>
            Đóng
          </Button>
        </div>
      </div>
    </Modal>
  );
}
