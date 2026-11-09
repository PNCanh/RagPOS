"use client";
import { useState } from "react";
import {
  Button,
  EmptyState,
  Icon,
  PageHeading,
  StatCard,
} from "@/components/ui";
import { RevenueChart } from "@/components/revenue-chart";
import { useDemo } from "@/features/demo/provider";
import { collectReport, getPeriod } from "./report-data";
import {
  downloadExcel,
  formatDate,
  formatMoney,
  formatNumber,
} from "@/lib/format";
const PERIODS = [
  { id: "today", label: "Hôm nay" },
  { id: "yesterday", label: "Hôm qua" },
  { id: "week", label: "Tuần trước" },
  { id: "month", label: "Theo tháng" },
  { id: "custom", label: "Thời gian tự chọn" },
];
export function ReportsScreen() {
  const { storeId: activeStoreId, stores, orders, returns, notify } = useDemo();
  const [exporting, setExporting] = useState(false);
  const [reportStoreId, setStoreId] = useState<string | null>(null);
  const storeId = reportStoreId ?? activeStoreId;
  const [period, setPeriod] = useState("week");
  const [start, setStart] = useState("2026-10-05");
  const [end, setEnd] = useState("2026-10-11");
  const valid = Boolean(start && end && start <= end);
  const { days, totals, revenue } = collectReport(
    storeId,
    valid ? start : "9999",
    valid ? end : "0000",
    orders,
    returns,
  );
  function choosePeriod(value: string) {
    setPeriod(value);
    if (value !== "custom") {
      const [from, to] = getPeriod(value);
      setStart(from);
      setEnd(to);
    }
  }
  async function exportReport() {
    if (exporting || !valid || !days.length) return;
    setExporting(true);
    try {
      await downloadExcel(
        `bao-cao-${start}-${end}.xlsx`,
        [
          ["Hộ kinh doanh", "RagPOS Demo"],
          [
            "Cửa hàng",
            stores.find((item) => item.id === storeId)?.name ??
              "Tất cả cửa hàng",
          ],
          ["Từ ngày", start, "Đến ngày", end],
          ["Múi giờ", "Asia/Ho_Chi_Minh", "Tiền tệ", "VND"],
          ["Nguồn", "Dữ liệu mẫu giao diện"],
          [
            "Ngày",
            "Số đơn",
            "Số khách",
            "Tiền hàng",
            "Giảm giá",
            "Trước hoàn tiền",
            "Tiền hoàn",
            "Sau hoàn tiền",
          ],
          ...days.map((row) => [
            row.date,
            row.orders,
            row.customers,
            row.gross,
            row.discount,
            row.gross - row.discount,
            row.refund,
            row.gross - row.discount - row.refund,
          ]),
          [
            "TỔNG CỘNG",
            totals.orders,
            totals.customers,
            totals.gross,
            totals.discount,
            totals.gross - totals.discount,
            totals.refund,
            revenue,
          ],
        ],
        {
          sheetName: "Bao cao kinh doanh",
          headerRow: 5,
          moneyColumns: [3, 4, 5, 6, 7],
        },
      );
    } catch {
      notify("Không thể xuất file Excel. Vui lòng thử lại.");
    } finally {
      setExporting(false);
    }
  }
  const customerWeights = [
    24, 36, 48, 115, 132, 69, 46, 41, 59, 98, 76, 42, 26,
  ];
  const moneyWeights = [2, 3, 4.5, 12, 13.5, 7, 4, 3.5, 5.5, 12.5, 8, 6, 4];
  function distribute(total: number, weights: number[]) {
    const sum = weights.reduce((a, b) => a + b, 0);
    const values = weights.map((weight) => Math.floor((total * weight) / sum));
    values[values.length - 1] += total - values.reduce((a, b) => a + b, 0);
    return values;
  }
  const customers = distribute(totals.customers, customerWeights);
  const amounts = distribute(revenue, moneyWeights);
  return (
    <>
      <PageHeading
        title="Báo cáo kinh doanh"
        description="Theo dõi doanh thu, số khách và hiệu quả bán hàng theo thời gian."
        actions={
          <Button
            variant="secondary"
            onClick={exportReport}
            disabled={exporting || !valid || !days.length}
            aria-busy={exporting}
          >
            <Icon name="download" size={16} />
            {exporting ? "Đang xuất…" : "Xuất Excel"}
          </Button>
        }
      />
      <div>
        <div className="report-toolbar">
          <label className="field">
            <span className="section-label">CỬA HÀNG</span>
            <select
              aria-label="Cửa hàng báo cáo"
              value={storeId}
              onChange={(e) => setStoreId(e.target.value)}
            >
              <option value="">Tất cả cửa hàng</option>
              {stores.map((store) => (
                <option key={store.id} value={store.id}>
                  {store.name}
                </option>
              ))}
            </select>
          </label>
          <div className="report-filter-pills">
            {PERIODS.map((item) => (
              <button
                key={item.id}
                className={period === item.id ? "selected" : ""}
                onClick={() => choosePeriod(item.id)}
              >
                {item.label}
              </button>
            ))}
          </div>
        </div>
        {period === "custom" && (
          <div className="form-grid" style={{ maxWidth: 520, marginTop: 16 }}>
            <label className="field">
              Từ ngày
              <input
                type="date"
                value={start}
                onChange={(e) => setStart(e.target.value)}
              />
            </label>
            <label className="field">
              Đến ngày
              <input
                type="date"
                value={end}
                onChange={(e) => setEnd(e.target.value)}
              />
            </label>
          </div>
        )}
        {!valid && (
          <p className="form-error" role="alert">
            Ngày bắt đầu phải nhỏ hơn hoặc bằng ngày kết thúc.
          </p>
        )}
        <div className="report-summary">
          <span>
            {valid
              ? `${formatDate(start)} – ${formatDate(end)}`
              : "Khoảng thời gian không hợp lệ"}{" "}
            ·{" "}
            {stores.find((item) => item.id === storeId)?.name ??
              "Tất cả cửa hàng"}
          </span>
          <span>Dữ liệu mẫu · Asia/Ho_Chi_Minh · VND</span>
        </div>
      </div>
      <div className="stat-grid four">
        <StatCard
          label="Doanh thu sau hoàn tiền"
          value={formatMoney(revenue)}
          note="Đã trừ giảm giá và tiền hoàn"
        />
        <StatCard
          label="Đơn hàng hoàn tất"
          value={formatNumber(totals.orders)}
          note="Đơn hàng trong kỳ đã chọn"
        />
        <StatCard
          label="Tổng số khách"
          value={formatNumber(totals.customers)}
          note="Số lượt khách được phục vụ"
        />
        <StatCard
          label="Giá trị đơn trung bình"
          value={formatMoney(
            totals.orders
              ? (totals.gross - totals.discount) / totals.orders
              : 0,
          )}
          note="Doanh thu trước hoàn / số đơn"
        />
      </div>
      <section className="panel">
        <div className="panel-heading">
          <div>
            <h2>Biểu đồ doanh thu theo ngày</h2>
            <p className="subtle">
              Doanh thu thực thu trong khoảng thời gian đã chọn
            </p>
          </div>
          <span className="subtle">Đơn vị: triệu đồng</span>
        </div>
        <div className="panel-body">
          {days.length ? (
            <RevenueChart
              bars
              data={days.map((row) => ({
                date: row.date,
                amount: row.gross - row.discount - row.refund,
              }))}
            />
          ) : (
            <EmptyState text="Không có giao dịch mẫu trong khoảng thời gian này." />
          )}
        </div>
      </section>
      <section className="panel">
        <div className="panel-heading">
          <div>
            <h2>Số khách & doanh thu theo giờ</h2>
            <p className="subtle">
              Phân bố minh họa theo tổng của kỳ đang chọn
            </p>
          </div>
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Khung giờ</th>
                <th>Số khách</th>
                <th>Doanh thu</th>
              </tr>
            </thead>
            <tbody>
              {customerWeights.map((_, i) => (
                <tr key={i}>
                  <td>
                    {String(i + 8).padStart(2, "0")}:00–
                    {String(i + 9).padStart(2, "0")}:00
                  </td>
                  <td>{formatNumber(customers[i])}</td>
                  <td>{formatMoney(amounts[i])}</td>
                </tr>
              ))}
            </tbody>
            <tfoot>
              <tr>
                <td>Tổng cộng</td>
                <td>{formatNumber(totals.customers)}</td>
                <td>{formatMoney(revenue)}</td>
              </tr>
            </tfoot>
          </table>
        </div>
      </section>
      <section className="panel">
        <div className="panel-heading">
          <div>
            <h2>Bảng thống kê doanh thu chi tiết</h2>
            <p className="subtle">
              Đối chiếu số đơn, tiền hàng, giảm giá và tiền hoàn theo ngày
            </p>
          </div>
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>Ngày</th>
                <th>Tổng số đơn</th>
                <th>Tiền hàng</th>
                <th>Giảm giá / Voucher</th>
                <th>Tiền hoàn</th>
                <th>Thực thu</th>
              </tr>
            </thead>
            <tbody>
              {days.map((row) => (
                <tr key={row.date}>
                  <td>{formatDate(row.date)}</td>
                  <td>{row.orders}</td>
                  <td>{formatMoney(row.gross)}</td>
                  <td>{formatMoney(-row.discount)}</td>
                  <td>{formatMoney(row.refund)}</td>
                  <td>{formatMoney(row.gross - row.discount - row.refund)}</td>
                </tr>
              ))}
            </tbody>
            <tfoot>
              <tr>
                <td>TỔNG CỘNG ({days.length} ngày)</td>
                <td>{totals.orders}</td>
                <td>{formatMoney(totals.gross)}</td>
                <td>{formatMoney(-totals.discount)}</td>
                <td>{formatMoney(totals.refund)}</td>
                <td>{formatMoney(revenue)}</td>
              </tr>
            </tfoot>
          </table>
        </div>
        {!days.length && <EmptyState />}
        <div className="pagination">
          Hiển thị {days.length} ngày theo bộ lọc đã chọn
        </div>
      </section>
    </>
  );
}
