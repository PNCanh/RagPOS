"use client";
import Link from "next/link";
import { useState, type FormEvent } from "react";
import {
  Badge,
  Button,
  EmptyState,
  Modal,
  PageHeading,
  SearchInput,
} from "@/components/ui";
import { useDemo } from "@/features/demo/provider";
import { formatDate, formatMoney, normalizeText } from "@/lib/format";
import type { Order, ReturnRequest } from "@/types/ragpos";
export function InvoicesScreen() {
  const { orders, storeId } = useDemo();
  const [search, setSearch] = useState("");
  const [date, setDate] = useState("");
  const [status, setStatus] = useState("all");
  const matches = orders.filter(
    (order) =>
      (!storeId || order.storeId === storeId) &&
      normalizeText(`${order.code} ${order.customer}`).includes(
        normalizeText(search),
      ) &&
      (!date || order.date.startsWith(date)) &&
      (status === "all" || order.status === status),
  );
  return (
    <>
      <PageHeading
        title="Danh sách hóa đơn"
        description="Tra cứu lịch sử bán hàng và xem chi tiết từng giao dịch."
        actions={
          <Link className="button button-primary" href="/sales">
            Tạo đơn hàng
          </Link>
        }
      />
      <section className="panel">
        <div className="panel-toolbar">
          <SearchInput
            value={search}
            onChange={setSearch}
            placeholder="Tìm mã hóa đơn, tên khách hàng..."
          />
          <input
            aria-label="Ngày hóa đơn"
            type="date"
            style={{ width: 170 }}
            value={date}
            onChange={(e) => setDate(e.target.value)}
          />
          <select
            aria-label="Trạng thái hóa đơn"
            value={status}
            onChange={(e) => setStatus(e.target.value)}
          >
            <option value="all">Tất cả trạng thái</option>
            <option value="completed">Hoàn tất</option>
            <option value="cancelled">Đã hủy</option>
          </select>
          {(date || search || status !== "all") && (
            <Button
              variant="ghost"
              onClick={() => {
                setDate("");
                setSearch("");
                setStatus("all");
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
                <th>Mã hóa đơn</th>
                <th>Ngày / giờ</th>
                <th>Khách hàng</th>
                <th>Thanh toán</th>
                <th>Giá trị</th>
                <th>Trạng thái</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {matches.map((order) => (
                <tr key={order.id}>
                  <td>
                    <Link className="text-link" href={`/invoices/${order.id}`}>
                      {order.code}
                    </Link>
                  </td>
                  <td>
                    {formatDate(order.date)}
                    <p className="subtle">{order.date.slice(11, 16)}</p>
                  </td>
                  <td>{order.customer}</td>
                  <td>{order.method === "cash" ? "Tiền mặt" : "QR"}</td>
                  <td>{formatMoney(order.total)}</td>
                  <td>
                    <Badge
                      tone={order.status === "completed" ? "green" : "gray"}
                    >
                      {order.status === "completed" ? "Hoàn tất" : "Đã hủy"}
                    </Badge>
                  </td>
                  <td>
                    <Link className="text-link" href={`/invoices/${order.id}`}>
                      Chi tiết →
                    </Link>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {!matches.length && (
          <EmptyState text="Không tìm thấy hóa đơn phù hợp." />
        )}
        <div className="pagination">Hiển thị {matches.length} hóa đơn</div>
      </section>
    </>
  );
}
function ReturnForm({ order, onClose }: { order: Order; onClose: () => void }) {
  const { returns, setReturns, notify } = useDemo();
  const [quantities, setQuantities] = useState<Record<string, number>>({});
  const [reason, setReason] = useState("");
  const [error, setError] = useState("");
  const previous = returns.filter(
    (item) => item.orderId === order.id && item.status !== "rejected",
  );
  function remaining(productId: string, sold: number) {
    return (
      sold -
      previous
        .flatMap((item) => item.lines)
        .filter((line) => line.productId === productId)
        .reduce((sum, line) => sum + line.quantity, 0)
    );
  }
  const selectedValue = order.lines.reduce(
    (sum, line) => sum + line.price * (quantities[line.productId] ?? 0),
    0,
  );
  const subtotal = order.lines.reduce(
    (sum, line) => sum + line.price * line.quantity,
    0,
  );
  const previousAmount = previous.reduce((sum, item) => sum + item.amount, 0);
  const isFinalReturn = order.lines.every(
    (line) =>
      (quantities[line.productId] ?? 0) ===
      remaining(line.productId, line.quantity),
  );
  const amount = Math.min(
    Math.max(0, order.total - previousAmount),
    isFinalReturn
      ? order.total - previousAmount
      : Math.round((selectedValue * order.total) / subtotal),
  );
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const lines = order.lines
      .map((line) => ({
        productId: line.productId,
        quantity: quantities[line.productId] ?? 0,
      }))
      .filter((line) => line.quantity > 0);
    if (!lines.length || !reason.trim()) {
      setError("Chọn ít nhất một sản phẩm và nhập lý do trả hàng.");
      return;
    }
    if (
      lines.some((line) => {
        const original = order.lines.find(
          (item) => item.productId === line.productId,
        )!;
        return (
          !Number.isInteger(line.quantity) ||
          line.quantity > remaining(line.productId, original.quantity)
        );
      })
    ) {
      setError("Số lượng trả vượt số lượng còn được phép trả.");
      return;
    }
    const request: ReturnRequest = {
      id: `TH-${String(returns.length + 1).padStart(4, "0")}`,
      orderId: order.id,
      orderCode: order.code,
      reason: reason.trim(),
      lines,
      amount,
      status: "pending",
      stockReceived: false,
    };
    setReturns((items) => [request, ...items]);
    onClose();
    notify("Đã tạo yêu cầu trả hàng mẫu, chờ phê duyệt.");
  }
  return (
    <Modal title={`Trả hàng · ${order.code}`} onClose={onClose} wide>
      <form className="stack" onSubmit={submit}>
        {order.lines.map((line) => (
          <div className="row between" key={line.productId}>
            <div>
              <strong>{line.name}</strong>
              <p className="subtle">
                Còn được trả: {remaining(line.productId, line.quantity)} / đã
                bán: {line.quantity}
              </p>
            </div>
            <input
              aria-label={`Số lượng trả ${line.name}`}
              type="number"
              min="0"
              max={remaining(line.productId, line.quantity)}
              step="1"
              value={quantities[line.productId] ?? 0}
              onChange={(e) =>
                setQuantities((values) => ({
                  ...values,
                  [line.productId]: Number(e.target.value),
                }))
              }
              style={{ width: 90 }}
            />
          </div>
        ))}
        <label className="field">
          Lý do trả hàng
          <textarea
            required
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            placeholder="Nhập lý do trả hàng..."
          />
        </label>
        <div className="row between">
          <span>Tiền hoàn dự kiến sau phân bổ giảm giá</span>
          <strong>{formatMoney(amount)}</strong>
        </div>
        <p className="form-note">
          Hoàn tiền và tiếp nhận hàng về kho được theo dõi riêng. Đây là yêu cầu
          mẫu, chưa hoàn tiền thật.
        </p>
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose}>
            Hủy
          </Button>
          <Button>Gửi yêu cầu trả hàng</Button>
        </div>
      </form>
    </Modal>
  );
}
export function InvoiceDetailScreen({ id }: { id: string }) {
  const { orders, returns, stores } = useDemo();
  const [returning, setReturning] = useState(false);
  const order = orders.find((item) => item.id === id);
  if (!order)
    return (
      <EmptyState
        text="Không tìm thấy hóa đơn. Hóa đơn mẫu mới tạo sẽ mất khi tải lại trang."
        action={
          <Link className="button button-secondary" href="/invoices">
            Về danh sách hóa đơn
          </Link>
        }
      />
    );
  const requests = returns.filter((item) => item.orderId === id);
  const refunded = requests
    .filter((item) => item.status === "approved")
    .reduce((sum, item) => sum + item.amount, 0);
  return (
    <>
      <PageHeading
        title={`Hóa đơn ${order.code}`}
        description={`${formatDate(order.date)} · ${stores.find((item) => item.id === order.storeId)?.name}`}
        actions={
          <>
            <Button variant="secondary" onClick={() => window.print()}>
              In hóa đơn
            </Button>
            <Button
              onClick={() => setReturning(true)}
              disabled={refunded >= order.total}
            >
              Trả hàng
            </Button>
          </>
        }
      />
      <Link className="text-link no-print" href="/invoices">
        ← Danh sách hóa đơn
      </Link>
      <section className="panel panel-body">
        <dl className="detail-grid">
          <div>
            <dt>Khách hàng</dt>
            <dd>{order.customer}</dd>
          </div>
          <div>
            <dt>Trạng thái</dt>
            <dd>
              <Badge>Hoàn tất</Badge>
            </dd>
          </div>
          <div>
            <dt>Phương thức thanh toán</dt>
            <dd>{order.method === "cash" ? "Tiền mặt" : "QR"}</dd>
          </div>
          <div>
            <dt>Ghi chú</dt>
            <dd>{order.note || "Không có ghi chú"}</dd>
          </div>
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
                <th>Mã SKU</th>
                <th>Đơn giá tại thời điểm bán</th>
                <th>Số lượng</th>
                <th>Thành tiền</th>
              </tr>
            </thead>
            <tbody>
              {order.lines.map((line) => (
                <tr key={line.productId}>
                  <td>{line.name}</td>
                  <td>{line.sku}</td>
                  <td>{formatMoney(line.price)}</td>
                  <td>{line.quantity}</td>
                  <td>{formatMoney(line.price * line.quantity)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <div
          className="panel-body summary-lines"
          style={{ marginLeft: "auto", maxWidth: 450 }}
        >
          <div className="row between">
            <span>Tiền hàng</span>
            <strong>{formatMoney(order.total + order.discount)}</strong>
          </div>
          <div className="row between">
            <span>Giảm giá</span>
            <strong>{formatMoney(order.discount)}</strong>
          </div>
          <div className="row between total-line">
            <span>Đã thanh toán</span>
            <strong>{formatMoney(order.total)}</strong>
          </div>
          <div className="row between">
            <span>Tiền hoàn đã duyệt (mẫu)</span>
            <strong>{formatMoney(refunded)}</strong>
          </div>
        </div>
      </section>
      {requests.length > 0 && (
        <section className="panel panel-body stack">
          <h2>Yêu cầu trả hàng</h2>
          {requests.map((request) => (
            <div className="row between" key={request.id}>
              <span>
                {request.reason} · {formatMoney(request.amount)}
              </span>
              <Badge
                tone={
                  request.status === "pending"
                    ? "amber"
                    : request.status === "rejected"
                      ? "red"
                      : "green"
                }
              >
                {request.status === "pending"
                  ? "Chờ phê duyệt"
                  : request.status === "rejected"
                    ? "Đã từ chối"
                    : "Đã duyệt hoàn mẫu"}
              </Badge>
            </div>
          ))}
          <Link className="text-link" href="/returns">
            Quản lý trả hàng →
          </Link>
        </section>
      )}
      {returning && (
        <ReturnForm order={order} onClose={() => setReturning(false)} />
      )}
    </>
  );
}
export function ReturnsScreen() {
  const { returns, setReturns, orders, products, setProducts, role, notify } =
    useDemo();
  const [search, setSearch] = useState("");
  const [selected, setSelected] = useState<Order | null>(null);
  const matches = orders.filter((order) =>
    normalizeText(`${order.code} ${order.customer}`).includes(
      normalizeText(search),
    ),
  );
  function approve(id: string, status: "approved" | "rejected") {
    setReturns((items) =>
      items.map((item) =>
        item.id === id && item.status === "pending"
          ? { ...item, status }
          : item,
      ),
    );
    notify(
      status === "approved"
        ? "Đã duyệt và mô phỏng hoàn tiền. Chưa có giao dịch tiền thật."
        : "Đã từ chối yêu cầu trả hàng mẫu.",
    );
  }
  function receive(request: ReturnRequest) {
    if (request.stockReceived) return;
    if (
      request.lines.some(
        (line) => !products.some((product) => product.id === line.productId),
      )
    ) {
      notify("Thiếu sản phẩm đối chiếu; chưa thể nhập lại kho.");
      return;
    }
    setProducts((items) =>
      items.map((product) => ({
        ...product,
        stock:
          product.stock +
          (request.lines.find((line) => line.productId === product.id)
            ?.quantity ?? 0),
      })),
    );
    setReturns((items) =>
      items.map((item) =>
        item.id === request.id ? { ...item, stockReceived: true } : item,
      ),
    );
    notify("Đã ghi nhận nhận lại hàng nguyên vẹn trong dữ liệu kho mẫu.");
  }
  return (
    <>
      <PageHeading
        title="Trả hàng và hoàn tiền"
        description="Tra cứu đơn gốc, lập yêu cầu và theo dõi hoàn tiền riêng với nhận hàng về kho."
      />
      <section className="panel">
        <div className="panel-heading">
          <h2>Tra cứu đơn gốc</h2>
        </div>
        <div className="panel-body">
          <SearchInput
            value={search}
            onChange={setSearch}
            placeholder="Nhập mã hóa đơn hoặc tên khách hàng..."
          />
          <div className="product-picker-list">
            {matches.slice(0, 8).map((order) => (
              <button key={order.id} onClick={() => setSelected(order)}>
                <span>
                  <strong>{order.code}</strong>
                  <small className="muted" style={{ display: "block" }}>
                    {order.customer} · {formatDate(order.date)}
                  </small>
                </span>
                <strong>{formatMoney(order.total)} →</strong>
              </button>
            ))}
            {!matches.length && <EmptyState />}
          </div>
        </div>
      </section>
      <section className="panel">
        <div className="panel-heading">
          <h2>Danh sách yêu cầu trả hàng</h2>
          <Badge tone="gray">{returns.length}</Badge>
        </div>
        {returns.length ? (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Đơn gốc</th>
                  <th>Lý do</th>
                  <th>Tiền hoàn dự kiến</th>
                  <th>Phê duyệt / hoàn mẫu</th>
                  <th>Nhận hàng về kho</th>
                  <th>Thao tác</th>
                </tr>
              </thead>
              <tbody>
                {returns.map((request) => (
                  <tr key={request.id}>
                    <td>
                      <Link
                        className="text-link"
                        href={`/invoices/${request.orderId}`}
                      >
                        {request.orderCode}
                      </Link>
                    </td>
                    <td>{request.reason}</td>
                    <td>{formatMoney(request.amount)}</td>
                    <td>
                      <Badge
                        tone={
                          request.status === "pending"
                            ? "amber"
                            : request.status === "approved"
                              ? "green"
                              : "red"
                        }
                      >
                        {request.status === "pending"
                          ? "Chờ phê duyệt"
                          : request.status === "approved"
                            ? "Đã duyệt hoàn mẫu"
                            : "Đã từ chối"}
                      </Badge>
                    </td>
                    <td>
                      {request.stockReceived
                        ? "Đã nhận nguyên vẹn"
                        : "Chưa nhận"}
                    </td>
                    <td>
                      <div className="table-actions">
                        {request.status === "pending" &&
                          (role === "owner" || role === "manager") && (
                            <>
                              <button
                                onClick={() => approve(request.id, "approved")}
                              >
                                Duyệt
                              </button>
                              <button
                                onClick={() => approve(request.id, "rejected")}
                              >
                                Từ chối
                              </button>
                            </>
                          )}
                        {request.status === "approved" &&
                          !request.stockReceived &&
                          (role === "owner" || role === "stock") && (
                            <button onClick={() => receive(request)}>
                              Nhận hàng nguyên vẹn
                            </button>
                          )}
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
      </section>
      {selected && (
        <ReturnForm order={selected} onClose={() => setSelected(null)} />
      )}
    </>
  );
}
