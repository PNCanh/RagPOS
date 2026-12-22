import { expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { pos } from "@/features/sales/api";
import { loadCounts, StockNotice } from "@/features/sales/stock";

it("deduplicates, batches and keeps a pending reduction separate from a count lock", async () => {
  const check = vi.spyOn(pos, "counts").mockImplementation(async ids => ids.map(productId => ({
    productId, isBeingCounted: productId === "1", countSessionExpiresAt: null,
    hasPendingNegativeAdjustment: productId === "2",
  })));
  const states = await loadCounts(["1", ...Array.from({ length: 501 }, (_, i) => String(i))]);
  expect(check.mock.calls.map(([ids]) => ids.length)).toEqual([500, 1]);
  expect(states.get("2")?.isBeingCounted).toBe(false);
  render(<><StockNotice state={states.get("1")} /><StockNotice state={states.get("2")} /></>);
  expect(screen.getByText(/Đang kiểm kê/)).toBeTruthy();
  expect(screen.getByText("Có điều chỉnh giảm chờ duyệt")).toBeTruthy();
  check.mockRestore();
});
