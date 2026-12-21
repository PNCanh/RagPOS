import fs from "node:fs";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { lookupInventoryOperation } from "@/features/inventory/api";
import {
  getProductReservations,
  listReconciliations,
  recheckReservation,
  searchReservationHistory,
} from "@/features/inventory/reservation-api";
import {
  isOperationStatusViewFor,
  isProductReservationsView,
  isRecheckResult,
  isReconciliationQueuePage,
  isReservationHistoryPage,
} from "@/lib/response-validators";
import { parseAlertSummary } from "@/features/inventory/voucher-helpers";

type ReservationFixture = {
  productReservations: {
    productId: string;
    reservedTotal: number;
    snapshotAt: string;
    lines: Array<Record<string, unknown>>;
  };
  reservationHistory: unknown;
  reconciliationQueue: unknown;
  recheckResult: {
    reconciliationId: string;
    reservationId: string;
    orderId: string;
    reservationStatus: string;
    requiresReconciliation: boolean;
    outcome: string;
    detail: string | null;
    occurredAt: string;
  };
  recheckLookup: unknown;
};

const fixturePath = path.resolve(process.cwd(), "tests/fixtures/reservation-contract.json");
const fixture = JSON.parse(fs.readFileSync(fixturePath, "utf8")) as ReservationFixture;

function mockJson(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

describe("Phase 3 Reservation Contract (Jackson Spring MVC -> Frontend)", () => {
  const originalFetch = globalThis.fetch;

  afterEach(() => {
    globalThis.fetch = originalFetch;
  });

  it("validates exact Spring Jackson serialized fixtures for all 5 Phase 3 responses", async () => {
    const productId = fixture.productReservations.productId;
    const reservationId = fixture.recheckResult.reservationId;

    expect(isProductReservationsView(fixture.productReservations, productId)).toBe(true);
    expect(isReservationHistoryPage(fixture.reservationHistory)).toBe(true);
    expect(isReconciliationQueuePage(fixture.reconciliationQueue)).toBe(true);
    expect(isRecheckResult(fixture.recheckResult, reservationId)).toBe(true);
    expect(
      isOperationStatusViewFor("RECHECK_RESERVATION", "recheck-k1", fixture.recheckLookup),
    ).toBe(true);

    globalThis.fetch = (async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.includes(`/balances/${productId}/reservations`)) {
        return mockJson(fixture.productReservations);
      }
      if (url.includes("/ledger/reservations")) {
        return mockJson(fixture.reservationHistory);
      }
      if (url.includes("/reconciliations?")) {
        return mockJson(fixture.reconciliationQueue);
      }
      if (url.includes(`/reconciliations/${reservationId}/recheck`)) {
        return mockJson(fixture.recheckResult);
      }
      if (url.includes("/operations/RECHECK_RESERVATION/recheck-k1")) {
        return mockJson(fixture.recheckLookup);
      }
      return mockJson({}, 404);
    }) as typeof fetch;

    const r1 = await getProductReservations(productId);
    expect(r1.reservedTotal).toBe(5);
    expect(r1.lines[0]?.orderId).toBe(fixture.productReservations.lines[0]?.orderId);

    const r2 = await searchReservationHistory({ productId });
    expect(r2.items).toHaveLength(1);
    expect(r2.items[0]?.action).toBe("RESERVE");

    const r3 = await listReconciliations({ page: 0, size: 20 });
    expect(r3.items).toHaveLength(1);
    expect(r3.items[0]?.lastOutcome).toBe("UNKNOWN");
    expect(r3.items[0]?.canManualRecheck).toBe(true);

    expect(
      isReconciliationQueuePage({
        ...r3,
        items: [{ ...r3.items[0], canManualRecheck: "yes" }],
      }),
    ).toBe(false);

    const r4 = await recheckReservation(reservationId, "recheck-k1");
    expect(r4.reservationStatus).toBe("EXPIRED");

    const r5 = await lookupInventoryOperation("RECHECK_RESERVATION", "recheck-k1");
    expect(r5.status).toBe("SUCCEEDED");
    expect(r5.resourceId).toBe(fixture.recheckResult.reconciliationId);
  });

  it("rejects privacy-leaking fields and reservedTotal mismatch (R18)", () => {
    const withPii = {
      ...fixture.productReservations,
      lines: [
        {
          ...fixture.productReservations.lines[0],
          customerPhone: "0901234567",
        },
      ],
    };
    expect(isProductReservationsView(withPii, fixture.productReservations.productId)).toBe(false);

    const mismatchedTotal = {
      ...fixture.productReservations,
      reservedTotal: 99,
    };
    expect(
      isProductReservationsView(mismatchedTotal, fixture.productReservations.productId),
    ).toBe(false);
  });

  it("parses R15 overdue and R17 late payment alert payloads cleanly", () => {
    const r15 = parseAlertSummary(
      JSON.stringify({
        reservationId: "res-1",
        orderId: "ord-1",
        expiresAt: "2026-12-16T08:54:00Z",
      }),
    );
    expect(r15.orderId).toBe("ord-1");
    expect(r15.humanText).toContain("Đơn hàng: ord-1");

    const r17 = parseAlertSummary(
      JSON.stringify({
        reservationId: "res-1",
        orderId: "ord-1",
        paymentId: "pay-1",
        paidAt: "2026-12-16T09:05:00Z",
      }),
    );
    expect(r17.paymentId).toBe("pay-1");
    expect(r17.humanText).toContain("Thanh toán: pay-1");
  });
});
