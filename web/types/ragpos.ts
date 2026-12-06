export type Role = "owner" | "manager" | "cashier" | "stock" | "admin";
export type Product = {
  id: string;
  sku: string;
  name: string;
  price: number;
  stock: number;
  reserved: number;
  minimum: number;
};
export type Store = {
  id: string;
  name: string;
  address: string;
  phone: string;
  active: boolean;
};
export type OrderLine = {
  productId: string;
  name: string;
  sku: string;
  price: number;
  quantity: number;
};
export type Order = {
  id: string;
  code: string;
  date: string;
  customer: string;
  storeId: string;
  lines: OrderLine[];
  discount: number;
  total: number;
  method: "cash" | "qr";
  status: "completed" | "cancelled";
  note: string;
};
export type ReturnRequest = {
  id: string;
  orderId: string;
  orderCode: string;
  reason: string;
  lines: { productId: string; quantity: number }[];
  amount: number;
  status: "pending" | "approved" | "rejected";
  stockReceived: boolean;
};
export type ReportRecord = {
  date: string;
  storeId: string;
  orders: number;
  customers: number;
  gross: number;
  discount: number;
  refund: number;
};
