import { useEffect, useState } from "react";
import { pos, type CountStatus } from "./api";

export async function loadCounts(ids: string[]) {
  const unique = [...new Set(ids)];
  const results = new Map<string, CountStatus>();
  for (let i = 0; i < unique.length; i += 500) {
    for (const row of await pos.counts(unique.slice(i, i + 500))) results.set(row.productId, row);
  }
  return results;
}

export function useCounts(ids: string[], revision: number) {
  const key = [...new Set(ids)].sort().join(",");
  const [snapshot, setSnapshot] = useState<{ key: string; data?: Map<string, CountStatus> }>();
  useEffect(() => {
    if (!key) return;
    let version = 0;
    let timer: ReturnType<typeof setTimeout>;
    async function refresh() {
      const request = ++version;
      clearTimeout(timer);
      let delay = 15000;
      try {
        const data = await loadCounts(key.split(","));
        if (version !== request) return;
        setSnapshot({ key, data });
        for (const row of data.values()) {
          if (!row.countSessionExpiresAt) continue;
          const remaining = Date.parse(row.countSessionExpiresAt) - Date.now();
          if (remaining > 0) delay = Math.min(delay, remaining + 100);
        }
      } catch {
        if (version === request) setSnapshot({ key });
      }
      if (version === request) timer = setTimeout(refresh, delay);
    }
    void refresh();
    window.addEventListener("focus", refresh);
    document.addEventListener("visibilitychange", refresh);
    return () => {
      version++;
      clearTimeout(timer);
      window.removeEventListener("focus", refresh);
      document.removeEventListener("visibilitychange", refresh);
    };
  }, [key, revision]);
  return { data: snapshot?.data, unavailable: snapshot?.key === key && !snapshot.data };
}

function Countdown({ until }: { until: string }) {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const tick = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(tick);
  }, []);
  const seconds = Math.ceil((Date.parse(until) - now) / 1000);
  return seconds > 0 ? <> · {Math.floor(seconds / 60)}:{String(seconds % 60).padStart(2, "0")}</> : <> · Đang kiểm tra lại</>;
}

export function StockNotice({ state }: { state?: CountStatus }) {
  return <>
    {state?.isBeingCounted && <strong>Đang kiểm kê{state.countSessionExpiresAt &&
      <Countdown until={state.countSessionExpiresAt} />}</strong>}
    {state?.hasPendingNegativeAdjustment && <span>Có điều chỉnh giảm chờ duyệt</span>}
  </>;
}
