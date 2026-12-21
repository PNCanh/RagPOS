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
import { collectReport, getPeriod } from "@/features/reports/report-data";
import { formatDate, formatMoney, formatNumber } from "@/lib/format";
export function OverviewScreen() {
  // TODO(T05): load products, orders and reports from the real APIs.
  const products: { id: string; name: string; sku: string; stock: number; reserved: number }[] = [];
  const recent: { id: string; code: string; date: string; customer: string; total: number }[] = [];
  const [period, setPeriod] = useState("week");
  const [date, setDate] = useState(() => getPeriod("today")[0]);
  const today = collectReport();
  const [from, to] = getPeriod(period);
  const report = collectReport();
  const alerts = products;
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
              <small className="muted">Tổng doanh thu của kỳ đã chọn</small>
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
            <EmptyState text="Chưa có dữ liệu hóa đơn." />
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
          {!alerts.length && <EmptyState text="Chưa có dữ liệu tồn kho." />}
        </section>
      </div>
    </>
  );
}
