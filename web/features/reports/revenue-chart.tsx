"use client";
import { useId, useState } from "react";
import { formatMoney } from "@/lib/format";
import type { RevenueRow } from "@/types/report";

/**
 * Net revenue per period as thin columns on one baseline (single series, so no legend). Positive periods wear the
 * primary hue, negative ones (refunds above sales) the warm pole; every column carries its own hover / focus
 * tooltip and the table under the chart holds the same figures.
 */
export function RevenueChart({ rows }: { rows: RevenueRow[] }) {
  const width = 880;
  const height = 260;
  const left = 64;
  const right = 16;
  const top = 20;
  const bottom = 36;
  const innerW = width - left - right;
  const innerH = height - top - bottom;
  const [active, setActive] = useState<number | null>(null);
  const titleId = useId();

  const values = rows.map((r) => r.netAmount);
  const high = Math.max(0, ...values);
  const low = Math.min(0, ...values);
  const step = niceStep(high - low || 1);
  const max = Math.ceil(high / step) * step || step;
  const min = low < 0 ? Math.floor(low / step) * step : 0;
  const y = (value: number) => top + innerH * (1 - (value - min) / (max - min));
  const slot = innerW / Math.max(1, rows.length);
  const barWidth = Math.min(24, slot * 0.6);
  const x = (i: number) => left + slot * (i + 0.5);
  const ticks: number[] = [];
  for (let v = min; v <= max + 1e-6; v += step) ticks.push(v);
  const labelEvery = Math.max(1, Math.ceil(rows.length / 8));
  const current = active === null ? null : rows[active];

  return (
    <div className="chart-container" style={{ position: "relative" }}>
      <svg
        className="chart revenue-chart"
        viewBox={`0 0 ${width} ${height}`}
        role="img"
        aria-labelledby={titleId}
        preserveAspectRatio="xMidYMid meet"
        onMouseLeave={() => setActive(null)}
      >
        <title id={titleId}>{`Doanh thu thuần theo ${rows.length} kỳ`}</title>
        {ticks.map((value) => (
          <g key={value}>
            <line className="chart-grid" x1={left} x2={width - right} y1={y(value)} y2={y(value)} />
            <text x={left - 10} y={y(value) + 4} textAnchor="end">
              {compact(value)}
            </text>
          </g>
        ))}
        <line className="chart-baseline" x1={left} x2={width - right} y1={y(0)} y2={y(0)} />
        {rows.map((row, i) => {
          const positive = row.netAmount >= 0;
          const h = Math.abs(y(row.netAmount) - y(0));
          const topY = positive ? y(0) - h : y(0);
          return (
            <g key={row.period}>
              {/* hit target wider than the mark */}
              <rect
                x={x(i) - slot / 2}
                y={top}
                width={slot}
                height={innerH}
                fill="transparent"
                tabIndex={0}
                aria-label={`${row.label}: doanh thu thuần ${formatMoney(row.netAmount)}`}
                onMouseEnter={() => setActive(i)}
                onFocus={() => setActive(i)}
                onBlur={() => setActive(null)}
              />
              <path
                className={`chart-bar ${positive ? "positive" : "negative"} ${active === i ? "active" : ""}`}
                d={roundedColumn(x(i) - barWidth / 2, topY, barWidth, Math.max(h, row.netAmount === 0 ? 0 : 1), positive)}
                pointerEvents="none"
              />
              {i % labelEvery === 0 && (
                <text x={x(i)} y={height - 12} textAnchor="middle">
                  {shortLabel(row)}
                </text>
              )}
            </g>
          );
        })}
      </svg>
      {current && active !== null && (
        <div
          className="chart-tooltip"
          role="status"
          style={{ left: `${((x(active) / width) * 100).toFixed(2)}%` }}
        >
          <strong>{formatMoney(current.netAmount)}</strong>
          <span>{current.label}</span>
          <small>
            Bán {formatMoney(current.salesAmount)} · Hoàn {formatMoney(current.refundAmount)} · {current.completedOrderCount} đơn
          </small>
        </div>
      )}
    </div>
  );
}

/** 4px rounded data end, square at the baseline. */
function roundedColumn(x: number, y: number, w: number, h: number, positive: boolean) {
  const r = Math.min(4, w / 2, h);
  if (h <= 0) return "";
  if (positive) {
    return `M${x},${y + h} V${y + r} Q${x},${y} ${x + r},${y} H${x + w - r} Q${x + w},${y} ${x + w},${y + r} V${y + h} Z`;
  }
  const b = y + h;
  return `M${x},${y} V${b - r} Q${x},${b} ${x + r},${b} H${x + w - r} Q${x + w},${b} ${x + w},${b - r} V${y} Z`;
}

function niceStep(range: number) {
  const rough = range / 4;
  const magnitude = 10 ** Math.floor(Math.log10(rough));
  const normalized = rough / magnitude;
  const nice = normalized <= 1 ? 1 : normalized <= 2 ? 2 : normalized <= 5 ? 5 : 10;
  return nice * magnitude;
}

function compact(value: number) {
  const abs = Math.abs(value);
  const sign = value < 0 ? "-" : "";
  if (abs >= 1_000_000_000) return `${sign}${trim(abs / 1_000_000_000)} tỷ`;
  if (abs >= 1_000_000) return `${sign}${trim(abs / 1_000_000)} tr`;
  if (abs >= 1_000) return `${sign}${trim(abs / 1_000)}K`;
  return `${sign}${abs}`;
}

function trim(value: number) {
  return new Intl.NumberFormat("vi-VN", { maximumFractionDigits: 1 }).format(value);
}

function shortLabel(row: RevenueRow) {
  if (row.period.includes("W")) return `T${row.period.split("W")[1]}`;
  if (row.period.length === 7) return `${row.period.slice(5)}/${row.period.slice(2, 4)}`;
  return row.label.slice(0, 5);
}
