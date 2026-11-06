import { formatDate, formatMoney } from "@/lib/format";
export function RevenueChart({
  data,
  bars = false,
}: {
  data: { date: string; amount: number }[];
  bars?: boolean;
}) {
  const width = 880,
    height = 240,
    left = 65,
    right = 20,
    top = 18,
    bottom = 38;
  const innerW = width - left - right,
    innerH = height - top - bottom;
  const low = Math.min(0, ...data.map((item) => item.amount));
  const high = Math.max(1000000, ...data.map((item) => item.amount));
  const max = Math.ceil(high / 5000000) * 5000000;
  const min = low < 0 ? Math.floor(low / 5000000) * 5000000 : 0;
  const y = (value: number) => top + innerH * (1 - (value - min) / (max - min));
  const x = (i: number) =>
    left + (innerW * (i + 0.5)) / Math.max(1, data.length);
  const points = data.map((item, i) => `${x(i)},${y(item.amount)}`).join(" ");
  return (
    <div
      className="chart-container"
      tabIndex={0}
      aria-label="Vùng biểu đồ, có thể cuộn ngang trên màn hình nhỏ"
    >
      <svg
        className="chart"
        viewBox={`0 0 ${width} ${height}`}
        role="img"
        aria-label={`Biểu đồ doanh thu gồm ${data.length} ngày`}
        preserveAspectRatio="xMidYMid meet"
      >
        {Array.from({ length: 5 }, (_, i) => {
          const value = min + ((max - min) * i) / 4;
          return (
            <g key={i}>
              <line
                className="chart-grid"
                x1={left}
                x2={width - right}
                y1={y(value)}
                y2={y(value)}
              />
              <text x={left - 12} y={y(value) + 4} textAnchor="end">
                {value / 1000000} triệu
              </text>
            </g>
          );
        })}
        {!bars && <polyline className="chart-line" points={points} />}
        {data.map((item, i) => (
          <g key={item.date}>
            <title>{`${formatDate(item.date)}: ${formatMoney(item.amount)}`}</title>
            {bars ? (
              <rect
                x={x(i) - Math.min(18, innerW / data.length / 3)}
                y={Math.min(y(item.amount), y(0))}
                width={Math.min(36, (innerW / data.length) * 0.6)}
                height={Math.max(1, Math.abs(y(item.amount) - y(0)))}
                rx="4"
                fill="#0f172a"
              />
            ) : (
              <circle
                className="chart-point"
                cx={x(i)}
                cy={y(item.amount)}
                r="4"
              />
            )}
            {(data.length <= 8 || i % Math.ceil(data.length / 7) === 0) && (
              <text x={x(i)} y={height - 12} textAnchor="middle">
                {formatDate(item.date).slice(0, 5)}
              </text>
            )}
          </g>
        ))}
      </svg>
    </div>
  );
}
