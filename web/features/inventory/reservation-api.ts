import { apiFetch } from "@/lib/api-client";
import {
  isProductReservationsView,
  isRecheckResult,
  isReconciliationQueuePage,
  isReservationHistoryPage,
} from "@/lib/response-validators";
import type {
  ProductReservationsView,
  RecheckResult,
  ReconciliationQueuePage,
  ReservationHistoryPage,
} from "@/types/product-inventory";

export async function getProductReservations(productId: string): Promise<ProductReservationsView> {
  return apiFetch<ProductReservationsView>(
    `/api/inventory/balances/${encodeURIComponent(productId)}/reservations`,
    {
      validateResponse: (v): v is ProductReservationsView =>
        isProductReservationsView(v, productId),
    },
  );
}

export async function searchReservationHistory({
  from,
  to,
  productId,
  orderId,
  action,
  page = 0,
  size = 20,
}: {
  from?: string;
  to?: string;
  productId?: string;
  orderId?: string;
  action?: string;
  page?: number;
  size?: number;
} = {}): Promise<ReservationHistoryPage> {
  const params = new URLSearchParams();
  if (from) params.set("from", from);
  if (to) params.set("to", to);
  if (productId) params.set("productId", productId);
  if (orderId) params.set("orderId", orderId);
  if (action) params.set("action", action);
  params.set("page", String(page));
  params.set("size", String(size));
  return apiFetch<ReservationHistoryPage>(`/api/inventory/ledger/reservations?${params.toString()}`, {
    validateResponse: isReservationHistoryPage,
  });
}

export async function listReconciliations({
  page = 0,
  size = 20,
}: {
  page?: number;
  size?: number;
} = {}): Promise<ReconciliationQueuePage> {
  const params = new URLSearchParams({
    page: String(page),
    size: String(size),
  });
  return apiFetch<ReconciliationQueuePage>(`/api/inventory/reconciliations?${params.toString()}`, {
    validateResponse: isReconciliationQueuePage,
  });
}

export async function recheckReservation(
  reservationId: string,
  idempotencyKey: string,
): Promise<RecheckResult> {
  return apiFetch<RecheckResult>(
    `/api/inventory/reconciliations/${encodeURIComponent(reservationId)}/recheck`,
    {
      method: "POST",
      idempotencyKey,
      validateResponse: (v): v is RecheckResult => isRecheckResult(v, reservationId),
    },
  );
}
