"use client";
import Link from "next/link";
import { useEffect, useState } from "react";
import {
  Badge,
  EmptyState,
  Icon,
  PageHeading,
  StatCard,
} from "@/components/ui";
import { customerApi } from "@/features/customers/api";
import { listBalances } from "@/features/inventory/api";
import { searchProducts } from "@/features/products/api";
import { reportApi } from "@/features/reports/api";
import { RevenueChart } from "@/features/reports/revenue-chart";
import { orderApi, pos } from "@/features/sales/api";
import { formatDate, formatMoney, formatNumber } from "@/lib/format";
import type { InventoryBalanceView } from "@/types/product-inventory";
import type { RevenueReport } from "@/types/report";

const PERIODS = [
  { id: "today", label: "Hôm nay", title: "trong ngày" },
  { id: "yesterday", label: "Hôm qua", title: "hôm qua" },
  { id: "week", label: "7 ngày", title: "7 ngày" },
  { id: "month", label: "1 tháng", title: "trong tháng" },
] as const;
type PeriodId = (typeof PERIODS)[number]["id"];

type RecentOrder = { id: string; code: string; date: string; customer: string; total: number };

const iso = (d: Date) =>
  `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;

function rangeFor(period: PeriodId): [string, string] {
  const now = new Date();
  const day = (offset: number) => iso(new Date(now.getFullYear(), now.getMonth(), now.getDate() + offset));
  if (period === "today") return [day(0), day(0)];
  if (period === "yesterday") return [day(-1), day(-1)];
  if (period === "month") return [iso(new Date(now.getFullYear(), now.getMonth(), 1)), day(0)];
  return [day(-6), day(0)];
}

function dateTime(value: string) {
  return new Date(value).toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh", dateStyle: "short", timeStyle: "short" });
}

async function customerName(orderId: string) {
  const { customerId } = await pos.customer(orderId);
  return customerId ? (await customerApi.get(customerId)).fullName : "Khách vãng lai";
}

/** Dashboard: report-service for revenue, product and inventory services for stock, order-service for invoices. */
export function OverviewScreen() {
  const [period, setPeriod] = useState<PeriodId>("week");
  const [date, setDate] = useState(() => rangeFor("today")[0]);
  const [from, to] = rangeFor(period);
  const [day, setDay] = useState<RevenueReport | null>();
  const [chart, setChart] = useState<RevenueReport | null>();
  const [productCount, setProductCount] = useState<number | null>();
  const [alerts, setAlerts] = useState<{ items: InventoryBalanceView[]; total: number } | null>();
  const [recent, setRecent] = useState<RecentOrder[] | null>();

  useEffect(() => {
    if (!date) return;
    let stopped = false;
    reportApi.revenue(date, date, "day")
      .then(data => { if (!stopped) setDay(data); })
      .catch(() => { if (!stopped) setDay(null); });
    return () => { stopped = true; };
  }, [date]);

  useEffect(() => {
    let stopped = false;
    reportApi.revenue(from, to, "day")
      .then(data => { if (!stopped) setChart(data); })
      .catch(() => { if (!stopped) setChart(null); });
    return () => { stopped = true; };
  }, [from, to]);

  useEffect(() => {
    let stopped = false;
    searchProducts({ status: "ACTIVE", size: 1 })
      .then(data => { if (!stopped) setProductCount(data.totalElements); })
      .catch(() => { if (!stopped) setProductCount(null); });
    listBalances({ underThreshold: true, size: 5 })
      .then(data => { if (!stopped) setAlerts({ items: data.items, total: data.totalElements }); })
      .catch(() => { if (!stopped) setAlerts(null); });
    orderApi.list({ status: "COMPLETED", size: 5 })
      .then(page => Promise.all(page.items.map(async order => ({
        id: order.orderId,
        code: order.orderNumber,
        date: order.createdAt,
        total: order.totalAmount,
        customer: await customerName(order.orderId).catch(() => "—"),
      }))))
      .then(rows => { if (!stopped) setRecent(rows); })
      .catch(() => { if (!stopped) setRecent(null); });
    return () => { stopped = true; };
  }, []);

  const unavailable = "Không tải được";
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
          value={day === null ? unavailable : day ? formatMoney(day.totals.netAmount) : "…"}
          note="Doanh thu thuần trong ngày đã chọn"
          icon="money"
        />
        <StatCard
          label="Đơn hàng"
          value={day === null ? unavailable : day ? formatNumber(day.totals.completedOrderCount) : "…"}
          note="Đơn hàng đã hoàn tất"
          icon="receipt"
        />
        <StatCard
          label="Sản phẩm"
          value={productCount === null ? unavailable : productCount === undefined ? "…" : formatNumber(productCount)}
          note="Sản phẩm đang kinh doanh"
          icon="box"
        />
      </div>
      <section className="panel">
        <div className="panel-heading">
          <div>
            <h2>Doanh thu {PERIODS.find((item) => item.id === period)?.title}</h2>
            <p className="subtle">
              {formatDate(from)} – {formatDate(to)}
            </p>
          </div>
          <div className="segmented">
            {PERIODS.map((item) => (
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
              <h1>{chart ? formatMoney(chart.totals.netAmount) : chart === null ? unavailable : "…"}</h1>
              <small className="muted">Doanh thu thuần (đã trừ tiền hoàn) của kỳ đã chọn</small>
            </div>
          </div>
          {chart === null && <EmptyState text="Không tải được báo cáo doanh thu." />}
          {chart && <RevenueChart rows={chart.rows} />}
        </div>
      </section>
      <div className="dashboard-bottom">
        <section className="panel">
          <div className="panel-heading">
            <h2>Hóa đơn gần đây</h2>
            <Link className="text-link" href="/invoices">
              Xem tất cả →
            </Link>
          </div>
          {recent && recent.length > 0 && <div className="table-scroll">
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
                    <td>{dateTime(order.date)}</td>
                    <td>{order.customer}</td>
                    <td>{formatMoney(order.total)}</td>
                    <td>
                      <Badge tone="green">Hoàn tất</Badge>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>}
          {recent?.length === 0 && <EmptyState text="Chưa có hóa đơn hoàn tất." />}
          {recent === null && <EmptyState text="Không tải được danh sách hóa đơn." />}
        </section>
        <section className="panel">
          <div className="panel-heading">
            <h2>Cảnh báo tồn kho</h2>
            <Badge tone="red">{alerts?.total ?? 0}</Badge>
          </div>
          {alerts?.items.map((product) => (
            <Link href="/inventory" key={product.productId} className="alert-product">
              <div>
                <strong>{product.productName}</strong>
                <p className="subtle">{product.sku}</p>
              </div>
              <Badge tone={product.availableQuantity ? "amber" : "red"}>
                {product.availableQuantity
                  ? `Còn ${formatNumber(product.availableQuantity)}`
                  : "Hết hàng"}
              </Badge>
            </Link>
          ))}
          {alerts?.items.length === 0 && <EmptyState text="Không có sản phẩm dưới ngưỡng tồn." />}
          {alerts === null && <EmptyState text="Không tải được dữ liệu tồn kho." />}
        </section>
      </div>
    </>
  );
}
