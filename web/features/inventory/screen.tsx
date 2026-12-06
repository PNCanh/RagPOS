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
  ADJUSTMENT_LABELS,
  MOVEMENT_LABELS,
  RESERVATION_LABELS,
  type AdjustmentStatus,
  type Balance,
  type MovementType,
  type ReservationHistory,
  type StockAdjustment,
  type StockCount,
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
  const [tab, setTab] = useState<"balances" | "history" | "counts">("balances");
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
        <button className={tab === "counts" ? "selected" : ""} onClick={() => setTab("counts")}>
          Kiểm kê
        </button>
      </div>
      {tab === "balances" ? <BalancesTab /> : tab === "history" ? <HistoryTab /> : <CountTab />}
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

function deltaTone(delta: number): "green" | "amber" | "gray" {
  return delta === 0 ? "gray" : delta > 0 ? "green" : "amber";
}

function signed(value: number, scale: number) {
  return `${value > 0 ? "+" : ""}${qty(value, scale)}`;
}

/**
 * FR-INV04 / FR-INV05: a count records the gap between the counted quantity and S at that moment; the warehouse
 * then asks for the delta to be applied and someone else (inventory.adjust.approve) approves. Approval adds the
 * delta to the S current at approval time, so a sale in between is not overwritten.
 */
function CountTab() {
  const { notify, hasPermission, user } = useSession();
  const canCount = hasPermission("inventory.count");
  const canApprove = hasPermission("inventory.adjust.approve");
  const [balances, setBalances] = useState<Balance[]>([]);
  const [counts, setCounts] = useState<StockCount[]>([]);
  const [adjustments, setAdjustments] = useState<StockAdjustment[]>([]);
  const [status, setStatus] = useState<AdjustmentStatus | "">("PENDING");
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [lastCount, setLastCount] = useState<StockCount | null>(null);
  const [requesting, setRequesting] = useState<StockCount | null>(null);
  const [deciding, setDeciding] = useState<{ adjustment: StockAdjustment; kind: "approve" | "reject" } | null>(null);
  const [reloadKey, setReloadKey] = useState(0);
  const reload = useCallback(() => {
    setLoading(true);
    setReloadKey((key) => key + 1);
  }, []);

  useEffect(() => {
    let cancelled = false;
    Promise.all([
      inventoryApi.balances({ page: 0, size: 200 }),
      inventoryApi.counts({ page: 0, size: PAGE_SIZE }),
      inventoryApi.adjustments({ status, page: 0, size: PAGE_SIZE }),
    ])
      .then(([balancePage, countPage, adjustmentPage]) => {
        if (cancelled) return;
        setBalances(balancePage.items);
        setCounts(countPage.items);
        setAdjustments(adjustmentPage.items);
        setError("");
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
  }, [status, reloadKey]);

  const products = useProductNames([
    ...balances.map((b) => b.productId),
    ...counts.map((c) => c.productId),
    ...adjustments.map((a) => a.productId),
  ]);
  const scaleOf = (productId: string) => balances.find((b) => b.productId === productId)?.quantityScale ?? 3;

  return (
    <>
      {canCount && (
        <section className="panel">
          <div className="panel-heading">
            <h2>Kiểm kê sản phẩm</h2>
            <span className="subtle">Ghi số thực đếm; tồn hệ thống không đổi cho tới khi điều chỉnh được duyệt</span>
          </div>
          <CountForm
            balances={balances}
            products={products}
            onCounted={(count) => {
              setLastCount(count);
              notify(
                count.deltaQuantity === 0
                  ? "Kiểm kê khớp với hệ thống."
                  : `Kiểm kê lệch ${signed(count.deltaQuantity, scaleOf(count.productId))} so với hệ thống.`,
              );
              reload();
            }}
          />
          {lastCount && (
            <div className="row between">
              <p className="muted">
                {productLabel(products, lastCount.productId)} · hệ thống {qty(lastCount.systemQuantity, scaleOf(lastCount.productId))} ·
                thực đếm {qty(lastCount.actualQuantity, scaleOf(lastCount.productId))} · lệch{" "}
                <Badge tone={deltaTone(lastCount.deltaQuantity)}>{signed(lastCount.deltaQuantity, scaleOf(lastCount.productId))}</Badge>
              </p>
              {lastCount.deltaQuantity !== 0 && !lastCount.adjustmentId && (
                <Button variant="secondary" onClick={() => setRequesting(lastCount)}>
                  Gửi yêu cầu điều chỉnh
                </Button>
              )}
            </div>
          )}
        </section>
      )}

      <section className="panel">
        <div className="panel-heading">
          <h2>Yêu cầu điều chỉnh tồn</h2>
          <span className="subtle">{formatNumber(adjustments.length)} yêu cầu</span>
        </div>
        <div className="panel-toolbar">
          <select
            aria-label="Trạng thái yêu cầu"
            value={status}
            onChange={(e) => {
              setStatus(e.target.value as AdjustmentStatus | "");
              setLoading(true);
            }}
          >
            <option value="PENDING">Chờ duyệt</option>
            <option value="APPROVED">Đã duyệt</option>
            <option value="REJECTED">Đã từ chối</option>
            <option value="">Tất cả</option>
          </select>
          <Button variant="secondary" onClick={reload} disabled={loading}>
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
                <th>Thời điểm</th>
                <th>Sản phẩm</th>
                <th>Hệ thống → thực đếm</th>
                <th>Chênh lệch</th>
                <th>Lý do</th>
                <th>Người yêu cầu</th>
                <th>Trạng thái</th>
                <th>Thao tác</th>
              </tr>
            </thead>
            <tbody>
              {adjustments.map((item) => {
                const scale = scaleOf(item.productId);
                const own = item.requestedBy === user?.userId;
                return (
                  <tr key={item.adjustmentId}>
                    <td>{formatDateTime(item.createdAt)}</td>
                    <td title={item.productId}>{productLabel(products, item.productId)}</td>
                    <td>
                      {qty(item.systemQuantity, scale)} → {qty(item.actualQuantity, scale)}
                    </td>
                    <td>
                      <Badge tone={deltaTone(item.deltaQuantity)}>{signed(item.deltaQuantity, scale)}</Badge>
                    </td>
                    <td>{item.reason}</td>
                    <td title={item.requestedBy}>{own ? "Bạn" : shortId(item.requestedBy)}</td>
                    <td>
                      <Badge tone={item.status === "APPROVED" ? "green" : item.status === "REJECTED" ? "gray" : "amber"}>
                        {ADJUSTMENT_LABELS[item.status]}
                      </Badge>
                      {item.decisionReason && <div className="muted">{item.decisionReason}</div>}
                    </td>
                    <td>
                      {canApprove && item.status === "PENDING" && (
                        <div className="table-actions">
                          <button onClick={() => setDeciding({ adjustment: item, kind: "approve" })} disabled={own} title={own ? "Người duyệt phải khác người yêu cầu" : undefined}>
                            Duyệt
                          </button>
                          <button onClick={() => setDeciding({ adjustment: item, kind: "reject" })}>Từ chối</button>
                        </div>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
        {!loading && !adjustments.length && <EmptyState text="Không có yêu cầu điều chỉnh nào ở trạng thái này." />}
        <p className="subtle">
          Khi duyệt, chênh lệch được cộng vào tồn hiện tại (không ghi đè bằng số đếm): kiểm kê 100 → 95, bán thêm 10 rồi duyệt thì tồn là 85.
          Người duyệt phải khác người yêu cầu; tồn sau điều chỉnh không được âm hay thấp hơn lượng đang giữ.
        </p>
      </section>

      <section className="panel">
        <div className="panel-heading">
          <h2>Phiếu kiểm kê gần đây</h2>
          <span className="subtle">{formatNumber(counts.length)} phiếu</span>
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Thời điểm</th>
                <th>Sản phẩm</th>
                <th>Hệ thống</th>
                <th>Thực đếm</th>
                <th>Chênh lệch</th>
                <th>Ghi chú</th>
                <th>Thao tác</th>
              </tr>
            </thead>
            <tbody>
              {counts.map((item) => {
                const scale = scaleOf(item.productId);
                return (
                  <tr key={item.countId}>
                    <td>{formatDateTime(item.countedAt)}</td>
                    <td title={item.productId}>{productLabel(products, item.productId)}</td>
                    <td>{qty(item.systemQuantity, scale)}</td>
                    <td>{qty(item.actualQuantity, scale)}</td>
                    <td>
                      <Badge tone={deltaTone(item.deltaQuantity)}>{signed(item.deltaQuantity, scale)}</Badge>
                    </td>
                    <td>{item.note ?? "—"}</td>
                    <td>
                      {item.adjustmentId ? (
                        <span className="muted">Đã gửi yêu cầu</span>
                      ) : canCount && item.deltaQuantity !== 0 ? (
                        <div className="table-actions">
                          <button onClick={() => setRequesting(item)}>Yêu cầu điều chỉnh</button>
                        </div>
                      ) : (
                        <span className="muted">—</span>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
        {!loading && !counts.length && <EmptyState text="Chưa có phiếu kiểm kê." />}
      </section>

      {requesting && (
        <RequestAdjustmentDialog
          count={requesting}
          label={productLabel(products, requesting.productId)}
          scale={scaleOf(requesting.productId)}
          pending={adjustments.find((a) => a.productId === requesting.productId && a.status === "PENDING") ?? null}
          onClose={() => setRequesting(null)}
          onSaved={() => {
            setRequesting(null);
            setLastCount((current) => (current && current.countId === requesting.countId ? { ...current, adjustmentId: "sent" } : current));
            notify("Đã gửi yêu cầu điều chỉnh, chờ người có quyền duyệt.");
            reload();
          }}
        />
      )}
      {deciding && (
        <DecisionDialog
          adjustment={deciding.adjustment}
          kind={deciding.kind}
          label={productLabel(products, deciding.adjustment.productId)}
          scale={scaleOf(deciding.adjustment.productId)}
          onClose={() => setDeciding(null)}
          onSaved={(message) => {
            setDeciding(null);
            notify(message);
            reload();
          }}
        />
      )}
    </>
  );
}

function CountForm({
  balances,
  products,
  onCounted,
}: {
  balances: Balance[];
  products: ReturnType<typeof useProductNames>;
  onCounted: (count: StockCount) => void;
}) {
  const [productId, setProductId] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const balance = balances.find((b) => b.productId === productId);
  const step = balance && balance.quantityScale > 0 ? String(1 / 10 ** balance.quantityScale) : "1";
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    const data = new FormData(form);
    const counted = Number(String(data.get("counted") ?? "").trim());
    const note = String(data.get("note") ?? "").trim();
    if (!productId) {
      setError("Chọn sản phẩm cần kiểm kê.");
      return;
    }
    if (!Number.isFinite(counted) || counted < 0) {
      setError("Số lượng thực đếm không được âm.");
      return;
    }
    setBusy(true);
    setError("");
    try {
      const count = await inventoryApi.createCount({ productId, countedQuantity: counted, note: note || undefined });
      form.reset();
      setProductId("");
      onCounted(count);
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }
  return (
    <form className="panel-toolbar" onSubmit={submit}>
      <label className="field">
        Sản phẩm
        <select aria-label="Sản phẩm kiểm kê" value={productId} onChange={(e) => setProductId(e.target.value)} required>
          <option value="">— Chọn sản phẩm —</option>
          {balances.map((b) => (
            <option key={b.productId} value={b.productId}>
              {productLabel(products, b.productId)} · tồn {qty(b.onHandQuantity, b.quantityScale)} {b.unitCode}
            </option>
          ))}
        </select>
      </label>
      <Field label={`Thực đếm${balance ? ` (${balance.unitCode})` : ""}`} name="counted" type="number" min="0" step={step} placeholder="Số lượng đếm được" required />
      <Field label="Ghi chú (không bắt buộc)" name="note" maxLength={500} placeholder="Ví dụ: kiểm kê cuối ngày, kệ A2..." />
      <Button disabled={busy}>{busy ? "Đang lưu…" : "Ghi phiếu kiểm kê"}</Button>
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
    </form>
  );
}

function RequestAdjustmentDialog({
  count,
  label,
  scale,
  pending,
  onClose,
  onSaved,
}: {
  count: StockCount;
  label: string;
  scale: number;
  /** The product's open request, if any: the new one must replace it explicitly. */
  pending: StockAdjustment | null;
  onClose: () => void;
  onSaved: () => void;
}) {
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const reason = String(data.get("reason") ?? "").trim();
    const supersede = data.get("supersede") === "on";
    if (!reason) {
      setError("Yêu cầu điều chỉnh phải có lý do.");
      return;
    }
    setBusy(true);
    setError("");
    try {
      await inventoryApi.requestAdjustment({
        countId: count.countId,
        reason,
        supersedesId: supersede && pending ? pending.adjustmentId : undefined,
      });
      onSaved();
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }
  return (
    <Modal title="Yêu cầu điều chỉnh tồn" onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        <p className="muted">
          {label} · hệ thống {qty(count.systemQuantity, scale)} · thực đếm {qty(count.actualQuantity, scale)} · chênh lệch{" "}
          <strong>{signed(count.deltaQuantity, scale)}</strong>
        </p>
        <Field label="Lý do điều chỉnh" name="reason" maxLength={500} placeholder="Ví dụ: hao hụt khi xếp kệ, hàng vỡ, đếm sót..." required />
        {pending && (
          <label className="field">
            <span>
              <input type="checkbox" name="supersede" /> Thay thế yêu cầu đang chờ duyệt ({signed(pending.deltaQuantity, scale)}, {pending.reason})
            </span>
          </label>
        )}
        <p className="form-note">Chênh lệch sẽ được cộng vào tồn tại thời điểm duyệt; người duyệt phải khác bạn.</p>
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <div className="form-actions">
          <Button type="button" variant="secondary" onClick={onClose}>
            Hủy
          </Button>
          <Button disabled={busy}>{busy ? "Đang gửi…" : "Gửi yêu cầu"}</Button>
        </div>
      </form>
    </Modal>
  );
}

function DecisionDialog({
  adjustment,
  kind,
  label,
  scale,
  onClose,
  onSaved,
}: {
  adjustment: StockAdjustment;
  kind: "approve" | "reject";
  label: string;
  scale: number;
  onClose: () => void;
  onSaved: (message: string) => void;
}) {
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const note = String(new FormData(event.currentTarget).get("note") ?? "").trim();
    if (kind === "reject" && !note) {
      setError("Từ chối điều chỉnh phải có lý do.");
      return;
    }
    setBusy(true);
    setError("");
    try {
      if (kind === "approve") {
        const result = await inventoryApi.approveAdjustment(adjustment.adjustmentId, note || undefined);
        onSaved(`Đã duyệt điều chỉnh: tồn ${label} nay là ${qty(result.balance.onHandQuantity, scale)}.`);
      } else {
        await inventoryApi.rejectAdjustment(adjustment.adjustmentId, note);
        onSaved("Đã từ chối yêu cầu điều chỉnh.");
      }
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }
  return (
    <Modal title={kind === "approve" ? "Duyệt điều chỉnh tồn" : "Từ chối điều chỉnh tồn"} onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        <p className="muted">
          {label} · chênh lệch <strong>{signed(adjustment.deltaQuantity, scale)}</strong> · lý do: {adjustment.reason}
        </p>
        <Field
          label={kind === "approve" ? "Ghi chú (không bắt buộc)" : "Lý do từ chối"}
          name="note"
          maxLength={500}
          required={kind === "reject"}
          placeholder={kind === "approve" ? "Ví dụ: đã đối chiếu với phiếu kiểm kê" : "Ví dụ: cần kiểm kê lại, số liệu chưa khớp"}
        />
        {kind === "approve" && (
          <p className="form-note">Chênh lệch được cộng vào tồn hiện tại; hệ thống từ chối nếu kết quả âm hoặc thấp hơn lượng đang giữ.</p>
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
          <Button variant={kind === "approve" ? "primary" : "danger"} disabled={busy}>
            {busy ? "Đang xử lý…" : kind === "approve" ? "Duyệt" : "Từ chối"}
          </Button>
        </div>
      </form>
    </Modal>
  );
}
