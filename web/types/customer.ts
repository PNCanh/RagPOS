/** Shapes returned by customer-service (`/api/customers`). */
export type CustomerStatus = "ACTIVE" | "INACTIVE";

export type Customer = {
  customerId: string;
  fullName: string;
  phone: string | null;
  email: string | null;
  address: string | null;
  status: CustomerStatus;
  createdAt: string;
  updatedAt: string;
};

export type CustomerInput = {
  fullName: string;
  phone?: string;
  email?: string;
  address?: string;
};

/** Fields left out stay unchanged; an empty string clears phone, email or address. */
export type CustomerUpdate = Partial<CustomerInput & { status: CustomerStatus }>;

export const CUSTOMER_STATUS_LABELS: Record<CustomerStatus, string> = {
  ACTIVE: "Đang giao dịch",
  INACTIVE: "Ngừng giao dịch",
};
