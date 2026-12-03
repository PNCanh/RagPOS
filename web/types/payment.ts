import type { Order, OrderHistoryEntry } from "./order";

/** Shapes returned by payment-service, as relayed through `/api/orders/{id}/payments`. */
export type PaymentMethod = "CASH" | "QR";

export type PaymentStatus = "PENDING" | "SUCCEEDED" | "FAILED" | "EXPIRED" | "REFUND_PENDING" | "REFUNDED";

export type Payment = {
  paymentId: string;
  orderId: string | null;
  method: PaymentMethod;
  status: PaymentStatus;
  amount: number;
  currency: string;
  cashReceived: number | null;
  cashChange: number | null;
  providerName: string | null;
  /** EMVCo payload to render as a QR image; null for cash. */
  qrPayload: string | null;
  expiresAt: string | null;
  paidAt: string | null;
  createdAt: string | null;
};

/** Answer of the checkout endpoints: the order after the step and the payment it rides on. */
export type Checkout = {
  order: Order;
  payment: Payment | null;
};

export const MOCK_PROVIDER = "MOCK_VIETQR";

/** `GET /api/orders/{id}/detail`: the order, its audit trail and the settling payment. */
export type OrderDetail = {
  order: Order;
  history: OrderHistoryEntry[];
  payment: Payment | null;
};
