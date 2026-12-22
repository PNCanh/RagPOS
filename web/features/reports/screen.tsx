"use client";
import Link from "next/link";
import { useEffect, useState } from "react";
import { Badge, Button, EmptyState, Icon, PageHeading, StatCard } from "@/components/ui";
import { reportApi } from "@/features/reports/api";
import { RevenueChart } from "@/features/reports/revenue-chart";
import { useSession } from "@/features/session/provider";
import { errorMessage } from "@/lib/api";
import { formatDate, formatMoney, formatNumber } from "@/lib/format";
import { SYNC_STATUS_LABELS, type GroupBy, type ProductReport, type ProductSort, type RevenueReport } from "@/types/report";

const PERIODS = [
  { id: "today", label: "Hôm nay" },
  { id: "7d", label: "7 ngày qua" },
  { id: "30d", label: "30 ngày qua" },
  { id: "month", label: "Tháng này" },
  { id: "custom", label: "Tự chọn" },
] as const;
type PeriodId = (typeof PERIODS)[number]["id"];

const GROUPS: { id: GroupBy; label: string }[] = [
  { id: "day", label: "Theo ngày" },
  { id: "week", label: "Theo tuần" },
  { id: "month", label: "Theo tháng" },
];

function isoDate(date: Date) {
  const y = date.getFullYear();
  const m = String(date.getMonth() + 1).padStart(2, "0");
  const d = String(date.getDate()).padStart(2, "0");
  return `${y}-${m}-${d}`;
}

function rangeFor(period: PeriodId): [string, string] {
  const today = new Date();
  const to = isoDate(today);
  if (period === "today") return [to, to];
  if (period === "7d") return [isoDate(new Date(today.getFullYear(), today.getMonth(), today.getDate() - 6)), to];
  if (period === "30d") return [isoDate(new Date(today.getFullYear(), today.getMonth(), today.getDate() - 29)), to];
  return [isoDate(new Date(today.getFullYear(), today.getMonth(), 1)), to];
}

function formatDateTime(value: string | null) {
  if (!value) return "—";
  return new Intl.DateTimeFormat("vi-VN", { dateStyle: "short", timeStyle: "short" }).format(new Date(value));
}

const PAGE_SIZE = 20;

/** Client-side paging of rows already loaded (a report spans at most 366 periods). */
function Pager({ page, total, unit, onPage }: { page: number; total: number; unit: string; onPage: (page: number) => void }) {
  const pages = Math.max(1, Math.ceil(total / PAGE_SIZE));
  if (total <= PAGE_SIZE) return null;
  return (
    <div className="pagination">
      <span>
        {PAGE_SIZE} {unit}/trang · Trang {page + 1} / {pages}
      </span>
      <div className="row">
        <Button variant="ghost" disabled={page <= 0} onClick={() => onPage(page - 1)}>
          Trước
        </Button>
        <Button variant="ghost" disabled={page + 1 >= pages} onClick={() => onPage(page + 1)}>
          Sau
        </Button>
      </div>
    </div>
  );
}

function quantity(value: number) {
  return new Intl.NumberFormat("vi-VN", { maximumFractionDigits: 3 }).format(value);
}

/** FR-REP03/04/05: revenue over time and by product from Report, with a CSV export of a frozen snapshot. */
export function ReportsScreen() {
  const { hasPermission, notify } = useSession();
  const canExport = hasPermission("report.export");
  const [period, setPeriod] = useState<PeriodId>("30d");
  const [[from, to], setRange] = useState<[string, string]>(() => rangeFor("30d"));
  const [groupBy, setGroupBy] = useState<GroupBy>("day");
  const [sort, setSort] = useState<ProductSort>("revenue");
  const [revenue, setRevenue] = useState<RevenueReport | null>(null);
  const [products, setProducts] = useState<ProductReport | null>(null);
  const [loadedKey, setLoadedKey] = useState("");
  const [error, setError] = useState("");
  const [exporting, setExporting] = useState<"TIME" | "PRODUCT" | null>(null);
  const [periodPage, setPeriodPage] = useState(0);
  const [productPage, setProductPage] = useState(0);
  const valid = Boolean(from && to && from <= to);
  const requestKey = `${from}|${to}|${groupBy}|${sort}`;
  const loading = valid && loadedKey !== requestKey;

  useEffect(() => {
    if (!valid) return;
    let cancelled = false;
    Promise.all([reportApi.revenue(from, to, groupBy), reportApi.products(from, to, sort)])
      .then(([time, byProduct]) => {
        if (cancelled) return;
        setRevenue(time);
        setProducts(byProduct);
        setPeriodPage(0);
        setProductPage(0);
        setLoadedKey(`${from}|${to}|${groupBy}|${sort}`);
        setError("");
      })
      .catch((err: unknown) => {
        if (cancelled) return;
        setLoadedKey(`${from}|${to}|${groupBy}|${sort}`);
        setError(errorMessage(err));
      });
    return () => {
      cancelled = true;
    };
  }, [from, to, groupBy, sort, valid]);

  function choosePeriod(value: PeriodId) {
    setPeriod(value);
    if (value !== "custom") setRange(rangeFor(value));
  }

  async function exportCsv(reportType: "TIME" | "PRODUCT") {
    if (exporting || !valid) return;
    setExporting(reportType);
    try {
      const snapshot = await reportApi.snapshot(
        reportType === "TIME" ? { reportType, from, to, groupBy } : { reportType, from, to, sort },
      );
      const file = await reportApi.export(snapshot.snapshotId);
      window.location.assign(reportApi.exportFileUrl(file.exportId));
      notify(`Đang tải ${file.fileName ?? "tệp CSV"} (phiên bản dữ liệu ${snapshot.dataVersion}).`);
    } catch (err) {
      notify(errorMessage(err, "Không xuất được tệp CSV. Vui lòng thử lại."));
    } finally {
      setExporting(null);
    }
  }

  const sync = revenue?.sync;
  const totals = revenue?.totals;
  const hasRows = Boolean(revenue && revenue.totals.completedOrderCount > 0);
  const methods = revenue?.byMethod;
  const cashSales = methods?.cashSalesAmount ?? 0;
  const transferSales = methods?.transferSalesAmount ?? 0;
  const refund = totals?.refundAmount ?? 0;

  return (
    <>
      <PageHeading
        title="Báo cáo kinh doanh"
        description="Doanh thu đã trừ tiền hoàn theo thời gian và theo sản phẩm, tính từ các đơn đã hoàn tất."
        actions={
          canExport ? (
            <Button variant="secondary" onClick={() => exportCsv("TIME")} disabled={Boolean(exporting) || !valid || !hasRows} aria-busy={exporting === "TIME"}>
              <Icon name="download" size={16} />
              {exporting === "TIME" ? "Đang xuất…" : "Xuất CSV"}
            </Button>
          ) : undefined
        }
      />
      <div>
        <div className="report-toolbar">
          <div className="report-filter-pills" role="group" aria-label="Khoảng thời gian">
            {PERIODS.map((item) => (
              <button key={item.id} className={period === item.id ? "selected" : ""} onClick={() => choosePeriod(item.id)}>
                {item.label}
              </button>
            ))}
          </div>
          <label className="field">
            <span className="section-label">NHÓM THEO</span>
            <select aria-label="Nhóm theo" value={groupBy} onChange={(e) => setGroupBy(e.target.value as GroupBy)}>
              {GROUPS.map((g) => (
                <option key={g.id} value={g.id}>
                  {g.label}
                </option>
              ))}
            </select>
          </label>
        </div>
        {period === "custom" && (
          <div className="form-grid" style={{ maxWidth: 520, marginTop: 16 }}>
            <label className="field">
              Từ ngày
              <input type="date" value={from} max={to || undefined} onChange={(e) => setRange([e.target.value, to])} />
            </label>
            <label className="field">
              Đến ngày
              <input type="date" value={to} min={from || undefined} onChange={(e) => setRange([from, e.target.value])} />
            </label>
          </div>
        )}
        {!valid && (
          <p className="form-error" role="alert">
            Ngày bắt đầu phải nhỏ hơn hoặc bằng ngày kết thúc.
          </p>
        )}
        <div className="report-summary">
          <span>{valid ? `${formatDate(from)} – ${formatDate(to)}` : "Khoảng thời gian không hợp lệ"}</span>
          {sync && revenue && (
            <span className="row" style={{ gap: 8 }}>
              <Badge tone={sync.syncStatus === "READY" ? "green" : sync.syncStatus === "ERROR" ? "red" : "gray"}>
                {SYNC_STATUS_LABELS[sync.syncStatus] ?? sync.syncStatus}
              </Badge>
              Phiên bản dữ liệu {sync.dataVersion} · cập nhật {formatDateTime(sync.lastDataAppliedAt)} · {revenue.timeZone} · {revenue.currency}
            </span>
          )}
        </div>
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
      </div>
      <div className="stat-grid six compact" style={{ opacity: loading ? 0.6 : 1 }}>
        <StatCard label="Tổng bán" value={formatMoney(totals?.salesAmount ?? 0)} note="Chuyển khoản + tiền mặt" />
        <StatCard label="Chuyển khoản" value={formatMoney(transferSales)} note="Thu qua chuyển khoản / QR" />
        <StatCard label="Tiền mặt" value={formatMoney(cashSales)} note="Thu bằng tiền mặt" />
        <StatCard
          label="Hoàn hàng"
          value={formatMoney(refund)}
          note={`Tiền mặt ${formatMoney(methods?.cashRefundAmount ?? 0)} · CK ${formatMoney(methods?.transferRefundAmount ?? 0)}`}
        />
        <StatCard label="Thực nhận" value={formatMoney(totals?.netAmount ?? 0)} note="Tổng bán − hoàn hàng" />
        <StatCard
          label="Tổng số hóa đơn"
          value={formatNumber(totals?.completedOrderCount ?? 0)}
          note={totals && totals.completedOrderCount ? `TB ${formatMoney(totals.salesAmount / totals.completedOrderCount)} / đơn` : "Chưa có đơn trong kỳ"}
        />
      </div>
      <section className="panel">
        <div className="panel-heading">
          <div>
            <h2>Doanh thu thuần {GROUPS.find((g) => g.id === groupBy)?.label.toLowerCase()}</h2>
            <p className="subtle">Kỳ không có giao dịch vẫn hiện bằng 0; kỳ hoàn nhiều hơn bán sẽ âm.</p>
          </div>
        </div>
        <div className="panel-body" style={{ opacity: loading ? 0.6 : 1 }}>
          {revenue && hasRows ? <RevenueChart rows={revenue.rows} /> : <EmptyState text="Chưa có đơn hoàn tất trong khoảng thời gian này." />}
        </div>
      </section>
      <section className="panel">
        <div className="panel-heading">
          <div>
            <h2>Bảng doanh thu theo kỳ</h2>
            <p className="subtle">Cùng số liệu với biểu đồ, kèm số đơn và tiền hoàn</p>
          </div>
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Kỳ</th>
                <th>Từ – đến</th>
                <th>Đơn hoàn tất</th>
                <th>Doanh thu bán</th>
                <th>Tiền hoàn</th>
                <th>Doanh thu thuần</th>
              </tr>
            </thead>
            <tbody>
              {(revenue?.rows ?? []).slice(periodPage * PAGE_SIZE, (periodPage + 1) * PAGE_SIZE).map((row) => (
                <tr key={row.period}>
                  <td>{row.label}</td>
                  <td className="muted">
                    {formatDate(row.periodStart)}
                    {row.periodEnd !== row.periodStart && ` – ${formatDate(row.periodEnd)}`}
                  </td>
                  <td>{formatNumber(row.completedOrderCount)}</td>
                  <td>{formatMoney(row.salesAmount)}</td>
                  <td>{formatMoney(row.refundAmount)}</td>
                  <td className={row.netAmount < 0 ? "text-danger" : ""}>{formatMoney(row.netAmount)}</td>
                </tr>
              ))}
            </tbody>
            {totals && (
              <tfoot>
                <tr>
                  <td>TỔNG CỘNG</td>
                  <td className="muted">{revenue?.rows.length} kỳ</td>
                  <td>{formatNumber(totals.completedOrderCount)}</td>
                  <td>{formatMoney(totals.salesAmount)}</td>
                  <td>{formatMoney(totals.refundAmount)}</td>
                  <td>{formatMoney(totals.netAmount)}</td>
                </tr>
              </tfoot>
            )}
          </table>
        </div>
        <Pager page={periodPage} total={revenue?.rows.length ?? 0} unit="kỳ" onPage={setPeriodPage} />
      </section>
      <section className="panel">
        <div className="panel-heading">
          <div>
            <h2>Doanh thu theo sản phẩm</h2>
            <p className="subtle">Số lượng và doanh thu thuần của từng sản phẩm; hoàn tiền tính vào ngày hoàn</p>
          </div>
          <div className="row">
            <select aria-label="Sắp xếp" value={sort} onChange={(e) => setSort(e.target.value as ProductSort)}>
              <option value="revenue">Doanh thu cao nhất</option>
              <option value="quantity">Bán chạy nhất</option>
            </select>
            {canExport && (
              <Button variant="secondary" onClick={() => exportCsv("PRODUCT")} disabled={Boolean(exporting) || !valid || !products?.rows.length} aria-busy={exporting === "PRODUCT"}>
                <Icon name="download" size={16} />
                CSV
              </Button>
            )}
          </div>
        </div>
        {products?.rows.length ? (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Sản phẩm</th>
                  <th>Đã bán</th>
                  <th>Đã trả</th>
                  <th>Doanh thu bán</th>
                  <th>Tiền hoàn</th>
                  <th>Doanh thu thuần</th>
                  <th></th>
                </tr>
              </thead>
              <tbody>
                {products.rows.slice(productPage * PAGE_SIZE, (productPage + 1) * PAGE_SIZE).map((row) => (
                  <tr key={row.productId}>
                    <td>
                      {row.productName ?? row.productId}
                      <small className="muted" style={{ display: "block" }}>
                        {row.sku ?? ""}
                      </small>
                    </td>
                    <td>
                      {quantity(row.soldQuantity)} {row.unitCode}
                    </td>
                    <td>{quantity(row.returnedQuantity)}</td>
                    <td>{formatMoney(row.salesAmount)}</td>
                    <td>{formatMoney(row.refundAmount)}</td>
                    <td className={row.netAmount < 0 ? "text-danger" : ""}>{formatMoney(row.netAmount)}</td>
                    <td>
                      <Link className="text-link" href={`/invoices?productId=${row.productId}`}>
                        Mở đơn liên quan
                      </Link>
                    </td>
                  </tr>
                ))}
              </tbody>
              <tfoot>
                <tr>
                  <td>TỔNG CỘNG</td>
                  <td colSpan={2} className="muted">
                    {products.rows.length} sản phẩm
                  </td>
                  <td>{formatMoney(products.totals.salesAmount)}</td>
                  <td>{formatMoney(products.totals.refundAmount)}</td>
                  <td>{formatMoney(products.totals.netAmount)}</td>
                  <td></td>
                </tr>
              </tfoot>
            </table>
            <Pager page={productPage} total={products.rows.length} unit="sản phẩm" onPage={setProductPage} />
          </div>
        ) : (
          <EmptyState text="Chưa có sản phẩm nào bán ra trong khoảng thời gian này." />
        )}
        {products && products.unallocatedRefundAmount > 0 && (
          <p className="form-note panel-body">
            Có {formatMoney(products.unallocatedRefundAmount)} tiền hoàn chưa gắn với dòng sản phẩm nào; khoản này nằm trong tổng tiền hoàn của kỳ nhưng không trừ vào sản phẩm.
          </p>
        )}
      </section>
    </>
  );
}
