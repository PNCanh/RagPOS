"use client";
import Link from "next/link";
import { useState } from "react";
import {
  Badge,
  EmptyState,
  Icon,
  PageHeading,
  StatCard,
} from "@/components/ui";
import { RevenueChart } from "@/components/revenue-chart";
import { useDemo } from "@/features/demo/provider";
import { DEMO_TODAY } from "@/features/demo/data";
import { collectReport, getPeriod } from "@/features/reports/report-data";
import { formatDate, formatMoney, formatNumber } from "@/lib/format";
export function OverviewScreen() {
  const { products, orders, returns, storeId } = useDemo();
  const [period, setPeriod] = useState("week");
  const [date, setDate] = useState(DEMO_TODAY);
  const today = collectReport(storeId, date, date, orders, returns);
  const [from, to] = getPeriod(period);
  const report = collectReport(storeId, from, to, orders, returns);
  const alerts = products.filter(
    (item) => item.stock - item.reserved < item.minimum,
  );
  const recent = orders.filter((item) => item.storeId === storeId).slice(0, 3);
  return (
    <>
      <PageHeading
        title="Tổng quan"
        description="Xin chào, đây là tình hình kinh doanh của cửa hàng."
        actions={
          <label className="row">
            <Icon name="calendar" size={16} />
            <input
              aria-label="Ngày tổng quan"
              type="date"
              value={date}
              onChange={(e) => setDate(e.target.value)}
              style={{ width: 165 }}
            />
          </label>
        }
      />
      <div className="stat-grid">
        <StatCard
          label="Doanh thu"
          value={formatMoney(today.revenue)}
          note="Tổng doanh thu trong ngày đã chọn"
          icon="money"
        />
        <StatCard
          label="Đơn hàng"
          value={formatNumber(today.totals.orders)}
          note="Đơn hàng đã hoàn tất"
          icon="receipt"
        />
        <StatCard
          label="Sản phẩm"
          value={formatNumber(products.length)}
          note="Sản phẩm đang quản lý"
          icon="box"
        />
      </div>
      <section className="panel">
        <div className="panel-heading">
          <div>
            <h2>
              Doanh thu{" "}
              {period === "week"
                ? "7 ngày"
                : period === "month"
                  ? "trong tháng"
                  : "trong ngày"}
            </h2>
            <p className="subtle">
              {formatDate(from)} – {formatDate(to)}
            </p>
          </div>
          <div className="segmented">
            {[
              { id: "today", label: "Hôm nay" },
              { id: "yesterday", label: "Hôm qua" },
              { id: "week", label: "7 ngày" },
              { id: "month", label: "1 tháng" },
            ].map((item) => (
              <button
                key={item.id}
                className={period === item.id ? "selected" : ""}
                onClick={() => setPeriod(item.id)}
              >
                {item.label}
              </button>
            ))}
          </div>
        </div>
        <div className="panel-body stack">
          <div className="stat-grid">
            <div>
              <p className="subtle">Tổng doanh thu</p>
              <h1>{formatMoney(report.revenue)}</h1>
              <small className="muted">Số liệu mẫu của kỳ đã chọn</small>
            </div>
            <div>
              <p className="subtle">Doanh thu bán sỉ</p>
              <h1>{formatMoney(report.revenue * 0.56)}</h1>
              <small className="muted">56% tổng doanh thu · minh họa</small>
            </div>
            <div>
              <p className="subtle">Doanh thu bán lẻ</p>
              <h1>{formatMoney(report.revenue * 0.44)}</h1>
              <small className="muted">44% tổng doanh thu · minh họa</small>
            </div>
          </div>
          <RevenueChart
            data={report.days.map((row) => ({
              date: row.date,
              amount: row.gross - row.discount - row.refund,
            }))}
          />
        </div>
      </section>
      <div className="dashboard-bottom">
        <section className="panel">
          <div className="panel-heading">
            <h2>Danh sách hóa đơn</h2>
            <Link className="text-link" href="/invoices">
              Xem tất cả →
            </Link>
          </div>
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Mã hóa đơn</th>
                  <th>Ngày / giờ</th>
                  <th>Khách hàng</th>
                  <th>Giá trị</th>
                  <th>Trạng thái</th>
                </tr>
              </thead>
              <tbody>
                {recent.map((order) => (
                  <tr key={order.id}>
                    <td>
                      <Link
                        className="text-link"
                        href={`/invoices/${order.id}`}
                      >
                        {order.code}
                      </Link>
                    </td>
                    <td>
                      {formatDate(order.date)}
                      <div className="subtle">{order.date.slice(11, 16)}</div>
                    </td>
                    <td>{order.customer}</td>
                    <td>{formatMoney(order.total)}</td>
                    <td>
                      <Badge>Hoàn tất</Badge>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {!recent.length && (
            <EmptyState text="Chưa có hóa đơn mẫu tại chi nhánh này." />
          )}
        </section>
        <section className="panel">
          <div className="panel-heading">
            <h2>Cảnh báo tồn kho</h2>
            <Badge tone="red">{alerts.length}</Badge>
          </div>
          {alerts.slice(0, 5).map((product) => (
            <Link href="/inventory" key={product.id} className="alert-product">
              <div>
                <strong>{product.name}</strong>
                <p className="subtle">{product.sku}</p>
              </div>
              <Badge tone={product.stock ? "amber" : "red"}>
                {product.stock
                  ? `Còn ${product.stock - product.reserved}`
                  : "Hết hàng"}
              </Badge>
            </Link>
          ))}
        </section>
      </div>
    </>
  );
}
