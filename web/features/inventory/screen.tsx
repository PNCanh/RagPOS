"use client";
import { useCallback, useEffect, useState, type FormEvent } from "react";
import {
  Badge,
  Button,
  EmptyState,
  Field,
  Modal,
  PageHeading,
  SearchInput,
  StatCard,
} from "@/components/ui";
import { useSession } from "@/features/session/provider";
import { errorMessage, newIdempotencyKey } from "@/lib/api";
import { formatNumber } from "@/lib/format";
import {
  MOVEMENT_LABELS,
  RESERVATION_LABELS,
  type Balance,
  type MovementType,
  type ReservationHistory,
  type StockTransaction,
} from "@/types/inventory";
import { inventoryApi } from "./api";
import { productLabel, useProductNames } from "@/features/products/use-product-names";

const PAGE_SIZE = 20;

function shortId(id: string) {
  return id.slice(0, 8).toUpperCase();
}

function formatDateTime(value: string) {
  return new Intl.DateTimeFormat("vi-VN", { dateStyle: "short", timeStyle: "short" }).format(new Date(value));
}

function qty(value: number, scale: number) {
  return new Intl.NumberFormat("vi-VN", { minimumFractionDigits: 0, maximumFractionDigits: scale }).format(value);
}

function stockStatus(balance: Balance): { label: string; tone: "green" | "amber" | "red" } {
  if (balance.availableQuantity <= 0) return { label: "Hết hàng", tone: "red" };
  if (balance.lowStock) return { label: "Sắp hết hàng", tone: "amber" };
  return { label: "Còn hàng", tone: "green" };
}

export function InventoryScreen() {
  const [tab, setTab] = useState<"balances" | "history">("balances");
  return (
    <>
      <PageHeading
        title="Quản lý kho"
        description="Tồn thực tế (S), lượng đang giữ cho đơn (R) và khả dụng A = S − R của từng sản phẩm."
      />
      <div className="tabs">
        <button className={tab === "balances" ? "selected" : ""} onClick={() => setTab("balances")}>
          Tồn kho
        </button>
        <button className={tab === "history" ? "selected" : ""} onClick={() => setTab("history")}>
          Lịch sử kho
        </button>
      </div>
      {tab === "balances" ? <BalancesTab /> : <HistoryTab />}
    </>
  );
}

function BalancesTab() {
  const { notify, hasPermission } = useSession();
  const canSetThreshold = hasPermission("inventory.threshold.manage");
  const canStockIn = hasPermission("inventory.stock_in");
  const canStockOut = hasPermission("inventory.stock_out");
  const [summary, setSummary] = useState<{ productCount: number; reservedTotal: number; lowStockCount: number } | null>(null);
  const [rows, setRows] = useState<Balance[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(0);
  const [lowOnly, setLowOnly] = useState(false);
  const [search, setSearch] = useState("");
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [selected, setSelected] = useState<Balance | null>(null);
  const [editing, setEditing] = useState<Balance | null>(null);
  const [movement, setMovement] = useState<{ balance: Balance; type: "in" | "out" } | null>(null);
  const [reloadKey, setReloadKey] = useState(0);

  const load = useCallback(() => {
    setLoading(true);
    setError("");
    setReloadKey((key) => key + 1);
  }, []);

  useEffect(() => {
    let cancelled = false;
    Promise.all([inventoryApi.summary(), inventoryApi.balances({ page, size: PAGE_SIZE, lowStock: lowOnly })])
      .then(([sum, pageResult]) => {
        if (cancelled) return;
        setSummary(sum);
        setRows(pageResult.items);
        setTotal(pageResult.totalItems);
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
  }, [page, lowOnly, reloadKey]);

  const products = useProductNames(rows.map((row) => row.productId));
  const visible = search
    ? rows.filter((row) => productLabel(products, row.productId).toLowerCase().includes(search.toLowerCase()))
    : rows;
  const pages = Math.max(1, Math.ceil(total / PAGE_SIZE));

  return (
    <>
      <div className="stat-grid">
        <StatCard
          label="Sản phẩm đang theo dõi"
          value={summary ? formatNumber(summary.productCount) : "—"}
          note="Có số dư tồn kho trong hộ kinh doanh"
          icon="box"
        />
        <StatCard
          label="Số lượng đang giữ"
          value={summary ? formatNumber(summary.reservedTotal) : "—"}
          note="Trong các đơn chưa hoàn tất"
          icon="cart"
        />
        <StatCard
          label="Sắp hết hàng"
          value={summary ? formatNumber(summary.lowStockCount) : "—"}
          note="Khả dụng thấp hơn mức tồn tối thiểu"
          icon="bell"
        />
      </div>
      <section className="panel">
        <div className="panel-heading">
          <h2>Số dư tồn kho</h2>
          <span className="subtle">{formatNumber(total)} sản phẩm</span>
        </div>
        <div className="panel-toolbar">
          <SearchInput value={search} onChange={setSearch} placeholder="Lọc theo tên hoặc SKU trong trang..." />
          <select
            aria-label="Lọc tồn kho"
            value={lowOnly ? "low" : "all"}
            onChange={(e) => {
              setLowOnly(e.target.value === "low");
              setPage(0);
              setLoading(true);
            }}
          >
            <option value="all">Tất cả sản phẩm</option>
            <option value="low">Sắp hết hàng</option>
          </select>
          <Button variant="secondary" onClick={load} disabled={loading}>
            Tải lại
          </Button>
        </div>
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Mã sản phẩm</th>
                <th>Đơn vị</th>
                <th>Tồn (S)</th>
                <th>Đang giữ (R)</th>
                <th>Khả dụng (A)</th>
                <th>Tối thiểu</th>
                <th>Trạng thái</th>
                <th>Thao tác</th>
              </tr>
            </thead>
            <tbody>
              {visible.map((row) => {
                const status = stockStatus(row);
                return (
                  <tr key={row.productId}>
                    <td>
                      <button className="text-link" onClick={() => setSelected(row)} title={row.productId}>
                        {productLabel(products, row.productId)}
                      </button>
                    </td>
                    <td>{row.unitCode}</td>
                    <td>{qty(row.onHandQuantity, row.quantityScale)}</td>
                    <td>{qty(row.reservedQuantity, row.quantityScale)}</td>
                    <td>
                      <strong>{qty(row.availableQuantity, row.quantityScale)}</strong>
                    </td>
                    <td>{row.minimumQuantity === null ? <span className="muted">Chưa đặt</span> : qty(row.minimumQuantity, row.quantityScale)}</td>
                    <td>
                      <Badge tone={status.tone}>{status.label}</Badge>
                    </td>
                    <td>
                      <div className="table-actions">
                        <button onClick={() => setSelected(row)}>Chi tiết</button>
                        {canSetThreshold && <button onClick={() => setEditing(row)}>Ngưỡng</button>}
                        {canStockIn && <button onClick={() => setMovement({ balance: row, type: "in" })}>Nhập</button>}
                        {canStockOut && row.availableQuantity > 0 && (
                          <button onClick={() => setMovement({ balance: row, type: "out" })}>Xuất</button>
                        )}
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
        {!loading && !visible.length && (
          <EmptyState text={lowOnly ? "Không có sản phẩm nào sắp hết hàng." : "Chưa có số dư tồn kho. Tạo sản phẩm để bắt đầu theo dõi."} />
        )}
        <div className="pagination">
          <span>
            {PAGE_SIZE} sản phẩm/trang · Trang {page + 1} / {pages}
          </span>
          <div className="row">
            <Button variant="ghost" disabled={page <= 0} onClick={() => setPage(page - 1)}>
              Trước
            </Button>
            <Button variant="ghost" disabled={page + 1 >= pages} onClick={() => setPage(page + 1)}>
              Sau
            </Button>
          </div>
        </div>
      </section>
      <p className="subtle">
        Mức tồn tối thiểu bằng 0 hoặc chưa đặt không tạo cảnh báo. Thêm sản phẩm mới ở mục Sản phẩm; tồn khởi tạo bằng 0.
      </p>
      {selected && <BalanceDetail balance={selected} onClose={() => setSelected(null)} />}
      {movement && (
        <MovementDialog
          balance={movement.balance}
          type={movement.type}
          label={productLabel(products, movement.balance.productId)}
          onClose={() => setMovement(null)}
          onSaved={(updated) => {
            setRows((items) => items.map((item) => (item.productId === updated.productId ? updated : item)));
            setMovement(null);
            notify(movement.type === "in" ? "Đã ghi nhận nhập kho." : "Đã ghi nhận xuất kho.");
            load();
          }}
        />
      )}
      {editing && (
        <ThresholdDialog
          balance={editing}
          onClose={() => setEditing(null)}
          onSaved={(updated) => {
            setRows((items) => items.map((item) => (item.productId === updated.productId ? updated : item)));
            setEditing(null);
            notify("Đã cập nhật mức tồn tối thiểu.");
            load();
          }}
        />
      )}
    </>
  );
}

/**
 * FR-INV02 / FR-INV03: one Idempotency-Key per opened dialog, so a retry after a network error
 * (same key, same payload) cannot add the quantity twice.
 */
function MovementDialog({
  balance,
  type,
  label,
  onClose,
  onSaved,
}: {
  balance: Balance;
  type: "in" | "out";
  label: string;
  onClose: () => void;
  onSaved: (updated: Balance) => void;
}) {
  const [idempotencyKey] = useState(() => newIdempotencyKey());
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const step = balance.quantityScale > 0 ? String(1 / 10 ** balance.quantityScale) : "1";
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const quantity = Number(String(data.get("quantity") ?? "").trim());
    const reason = String(data.get("reason") ?? "").trim();
    if (!Number.isFinite(quantity) || quantity <= 0) {
      setError("Số lượng phải lớn hơn 0.");
      return;
    }
    if (type === "out" && !reason) {
      setError("Xuất kho phải có lý do.");
      return;
    }
    if (type === "out" && quantity > balance.availableQuantity) {
      setError(`Chỉ còn ${qty(balance.availableQuantity, balance.quantityScale)} ${balance.unitCode} khả dụng.`);
      return;
    }
    setBusy(true);
    setError("");
    try {
      const result =
        type === "in"
          ? await inventoryApi.stockIn({ productId: balance.productId, quantity, reason: reason || undefined }, idempotencyKey)
          : await inventoryApi.stockOut({ productId: balance.productId, quantity, reason }, idempotencyKey);
      onSaved(result.balance);
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }
  return (
    <Modal title={type === "in" ? "Nhập kho" : "Xuất kho"} onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        <p className="muted">
          {label} · tồn {qty(balance.onHandQuantity, balance.quantityScale)} {balance.unitCode}
          {type === "out" && ` · khả dụng ${qty(balance.availableQuantity, balance.quantityScale)} ${balance.unitCode}`}
        </p>
        <Field
          label={`Số lượng (${balance.unitCode})`}
          name="quantity"
          type="number"
          min={step}
          step={step}
          max={type === "out" ? balance.availableQuantity : undefined}
          placeholder="Nhập số lượng..."
          required
        />
        <Field
          label={type === "out" ? "Lý do xuất kho" : "Lý do / chứng từ (không bắt buộc)"}
          name="reason"
          maxLength={500}
          placeholder={type === "out" ? "Ví dụ: hàng hỏng, hết hạn, chuyển trả nhà cung cấp..." : "Ví dụ: nhập hàng NCC A, phiếu NH-001..."}
          required={type === "out"}
        />
        {type === "out" && (
          <p className="form-note">Chỉ xuất được trong phần khả dụng A = S − R; lượng đang giữ cho đơn không bị trừ.</p>
        )}
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose}>
            Hủy
          </Button>
          <Button disabled={busy}>{busy ? "Đang lưu…" : type === "in" ? "Ghi nhận nhập" : "Ghi nhận xuất"}</Button>
        </div>
      </form>
    </Modal>
  );
}

function ThresholdDialog({
  balance,
  onClose,
  onSaved,
}: {
  balance: Balance;
  onClose: () => void;
  onSaved: (updated: Balance) => void;
}) {
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const raw = String(new FormData(event.currentTarget).get("minimum") ?? "").trim();
    setBusy(true);
    setError("");
    try {
      const updated = await inventoryApi.setMinimum(balance.productId, raw === "" ? null : Number(raw));
      onSaved(updated);
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }
  return (
    <Modal title="Mức tồn tối thiểu" onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        <p className="muted">
          Sản phẩm {shortId(balance.productId)} · khả dụng hiện tại {qty(balance.availableQuantity, balance.quantityScale)} {balance.unitCode}
        </p>
        <Field
          label="Ngưỡng cảnh báo (để trống để bỏ ngưỡng)"
          name="minimum"
          type="number"
          min="0"
          step={balance.quantityScale > 0 ? String(1 / 10 ** balance.quantityScale) : "1"}
          defaultValue={balance.minimumQuantity ?? ""}
        />
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose}>
            Hủy
          </Button>
          <Button disabled={busy}>{busy ? "Đang lưu…" : "Lưu"}</Button>
        </div>
      </form>
    </Modal>
  );
}

function BalanceDetail({ balance, onClose }: { balance: Balance; onClose: () => void }) {
  const [history, setHistory] = useState<StockTransaction[]>([]);
  const [error, setError] = useState("");
  useEffect(() => {
    inventoryApi
      .transactions({ productId: balance.productId, size: 10 })
      .then((res) => setHistory(res.items))
      .catch((err) => setError(errorMessage(err)));
  }, [balance.productId]);
  const status = stockStatus(balance);
  return (
    <Modal drawer title="Chi tiết tồn kho" onClose={onClose}>
      <p className="muted">Mã sản phẩm: {balance.productId}</p>
      <dl className="detail-grid">
        <div>
          <dt>Tồn thực tế (S)</dt>
          <dd>{qty(balance.onHandQuantity, balance.quantityScale)} {balance.unitCode}</dd>
        </div>
        <div>
          <dt>Đang giữ (R)</dt>
          <dd>{qty(balance.reservedQuantity, balance.quantityScale)} {balance.unitCode}</dd>
        </div>
        <div>
          <dt>Khả dụng (A)</dt>
          <dd>
            <strong>{qty(balance.availableQuantity, balance.quantityScale)} {balance.unitCode}</strong>
          </dd>
        </div>
        <div>
          <dt>Mức tồn tối thiểu</dt>
          <dd>{balance.minimumQuantity === null ? "Chưa đặt" : qty(balance.minimumQuantity, balance.quantityScale)}</dd>
        </div>
        <div>
          <dt>Trạng thái</dt>
          <dd>
            <Badge tone={status.tone}>{status.label}</Badge>
          </dd>
        </div>
        <div>
          <dt>Cập nhật</dt>
          <dd>{formatDateTime(balance.updatedAt)}</dd>
        </div>
      </dl>
      <h3>Biến động gần đây</h3>
      {error && <p className="form-error">{error}</p>}
      {!history.length && !error && <p className="muted">Chưa có giao dịch kho cho sản phẩm này.</p>}
      {history.map((item) => (
        <div className="history-entry" key={item.transactionId}>
          <div className="row between">
            <strong>{formatDateTime(item.occurredAt)}</strong>
            <Badge tone={item.quantityDelta > 0 ? "green" : "gray"}>{MOVEMENT_LABELS[item.movementType]}</Badge>
          </div>
          <p className="muted">
            {item.quantityDelta > 0 ? "+" : ""}
            {qty(item.quantityDelta, balance.quantityScale)} · S {qty(item.onHandBefore, balance.quantityScale)} → {qty(item.onHandAfter, balance.quantityScale)} · {item.reason}
          </p>
        </div>
      ))}
    </Modal>
  );
}

function HistoryTab() {
  const [kind, setKind] = useState<"stock" | "reservation">("stock");
  const [type, setType] = useState<MovementType | "">("");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [page, setPage] = useState(0);
  const [stock, setStock] = useState<StockTransaction[]>([]);
  const [reservations, setReservations] = useState<ReservationHistory[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");

  useEffect(() => {
    let cancelled = false;
    const range = {
      from: from ? new Date(from).toISOString() : undefined,
      to: to ? new Date(new Date(to).getTime() + 86_400_000).toISOString() : undefined,
    };
    const request =
      kind === "stock"
        ? inventoryApi.transactions({ type, ...range, page, size: PAGE_SIZE }).then((res) => {
            if (cancelled) return;
            setStock(res.items);
            setTotal(res.totalItems);
          })
        : inventoryApi.reservationHistory({ ...range, page, size: PAGE_SIZE }).then((res) => {
            if (cancelled) return;
            setReservations(res.items);
            setTotal(res.totalItems);
          });
    request
      .catch((err: unknown) => {
        if (!cancelled) setError(errorMessage(err));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [kind, type, from, to, page]);

  const pages = Math.max(1, Math.ceil(total / PAGE_SIZE));
  const count = kind === "stock" ? stock.length : reservations.length;
  const products = useProductNames([...stock.map((s) => s.productId), ...reservations.map((r) => r.productId)]);

  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>{kind === "stock" ? "Biến động tồn (S)" : "Giữ và giải phóng hàng (R)"}</h2>
        <span className="subtle">{formatNumber(total)} bản ghi</span>
      </div>
      <div className="panel-toolbar">
        <select
          aria-label="Loại lịch sử"
          value={kind}
          onChange={(e) => {
            setKind(e.target.value as "stock" | "reservation");
            setPage(0);
          }}
        >
          <option value="stock">Nhập / xuất / điều chỉnh</option>
          <option value="reservation">Giữ hàng theo đơn</option>
        </select>
        {kind === "stock" && (
          <select
            aria-label="Loại biến động"
            value={type}
            onChange={(e) => {
              setType(e.target.value as MovementType | "");
              setPage(0);
            }}
          >
            <option value="">Mọi loại</option>
            {(Object.keys(MOVEMENT_LABELS) as MovementType[]).map((key) => (
              <option key={key} value={key}>
                {MOVEMENT_LABELS[key]}
              </option>
            ))}
          </select>
        )}
        <label className="field">
          Từ ngày
          <input type="date" value={from} onChange={(e) => { setFrom(e.target.value); setPage(0); }} />
        </label>
        <label className="field">
          Đến ngày
          <input type="date" value={to} onChange={(e) => { setTo(e.target.value); setPage(0); }} />
        </label>
      </div>
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
      <div className="table-scroll">
        {kind === "stock" ? (
          <table>
            <thead>
              <tr>
                <th>Thời điểm</th>
                <th>Sản phẩm</th>
                <th>Loại</th>
                <th>Thay đổi</th>
                <th>S trước → sau</th>
                <th>Người / dịch vụ</th>
                <th>Lý do</th>
              </tr>
            </thead>
            <tbody>
              {stock.map((item) => (
                <tr key={item.transactionId}>
                  <td>{formatDateTime(item.occurredAt)}</td>
                  <td title={item.productId}>{productLabel(products, item.productId)}</td>
                  <td>
                    <Badge tone={item.quantityDelta > 0 ? "green" : item.movementType === "ADJUSTMENT" ? "amber" : "gray"}>
                      {MOVEMENT_LABELS[item.movementType]}
                    </Badge>
                  </td>
                  <td>
                    {item.quantityDelta > 0 ? "+" : ""}
                    {formatNumber(item.quantityDelta)}
                  </td>
                  <td>
                    {formatNumber(item.onHandBefore)} → {formatNumber(item.onHandAfter)}
                  </td>
                  <td>{item.actorUserId ? shortId(item.actorUserId) : (item.sourceService ?? "—")}</td>
                  <td>{item.reason}</td>
                </tr>
              ))}
            </tbody>
          </table>
        ) : (
          <table>
            <thead>
              <tr>
                <th>Thời điểm</th>
                <th>Sản phẩm</th>
                <th>Thao tác</th>
                <th>Thay đổi R</th>
                <th>R trước → sau</th>
                <th>Phần giữ</th>
                <th>Lý do</th>
              </tr>
            </thead>
            <tbody>
              {reservations.map((item) => (
                <tr key={item.historyId}>
                  <td>{formatDateTime(item.occurredAt)}</td>
                  <td title={item.productId}>{productLabel(products, item.productId)}</td>
                  <td>
                    <Badge tone={item.action === "RESERVE" ? "blue" : "gray"}>{RESERVATION_LABELS[item.action]}</Badge>
                  </td>
                  <td>
                    {item.quantityDelta > 0 ? "+" : ""}
                    {formatNumber(item.quantityDelta)}
                  </td>
                  <td>
                    {formatNumber(item.reservedBefore)} → {formatNumber(item.reservedAfter)}
                  </td>
                  <td title={item.reservationId}>{shortId(item.reservationId)}</td>
                  <td>{item.reason ?? "—"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
      {!loading && !count && <EmptyState text="Không có bản ghi trong khoảng đã chọn." />}
      <div className="pagination">
        <span>
          Trang {page + 1} / {pages}
        </span>
        <div className="row">
          <Button variant="ghost" disabled={page <= 0} onClick={() => setPage(page - 1)}>
            Trước
          </Button>
          <Button variant="ghost" disabled={page + 1 >= pages} onClick={() => setPage(page + 1)}>
            Sau
          </Button>
        </div>
      </div>
    </section>
  );
}
