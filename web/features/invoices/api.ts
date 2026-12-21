import { api } from "@/lib/api";

/** `GET /api/auth/invoice-header`: the caller's store and the issuer's name (null outside the store). */
export type InvoiceHeader = {
  businessName: string;
  taxCode: string;
  address: string | null;
  issuedByName: string | null;
};

export const invoiceApi = {
  header: (issuedBy: string) =>
    api.get<InvoiceHeader>(`/api/auth/invoice-header?issuedBy=${encodeURIComponent(issuedBy)}`),
};
