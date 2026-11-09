import type {
  Order,
  Product,
  ReportRecord,
  Role,
  Staff,
  Store,
  Tenant,
} from "@/types/ragpos";
// Deterministic UI fixtures. No passwords, tokens, or real customer data are stored.
export const DEMO_TODAY = "2026-10-12";
export const ROLE_LABELS: Record<Role, string> = {
  owner: "Chủ Hộ",
  manager: "Quản lý",
  cashier: "Thu ngân",
  stock: "Nhân viên kho",
  admin: "Admin",
};
export const INITIAL_STORES: Store[] = [
  {
    id: "central",
    name: "CN Trung tâm",
    address: "Quận 3, TP. Hồ Chí Minh",
    phone: "0900000001",
    active: true,
  },
  {
    id: "district1",
    name: "CN Quận 1",
    address: "Quận 1, TP. Hồ Chí Minh",
    phone: "0900000002",
    active: true,
  },
  {
    id: "district7",
    name: "CN Quận 7",
    address: "Quận 7, TP. Hồ Chí Minh",
    phone: "0900000003",
    active: true,
  },
  {
    id: "hanoi",
    name: "CN Hà Nội",
    address: "Đống Đa, Hà Nội",
    phone: "0900000004",
    active: true,
  },
];
export const INITIAL_PRODUCTS: Product[] = Array.from(
  { length: 45 },
  (_, i) => ({
    id: `p${i + 1}`,
    sku: `SKU-${String(i + 1).padStart(3, "0")}`,
    name: `Sản phẩm ${i < 26 ? String.fromCharCode(65 + i) : i + 1}`,
    price: [150000, 100000, 200000, 75000, 120000][i % 5],
    stock:
      i < 20
        ? [
            150, 80, 60, 8, 0, 120, 95, 72, 64, 110, 42, 90, 56, 130, 75, 48,
            66, 88, 100, 52,
          ][i]
        : 75 + ((i * 11) % 90),
    reserved: i === 0 ? 5 : i === 1 ? 2 : 0,
    minimum: 10,
  }),
);
export const INITIAL_ORDERS: Order[] = [
  {
    id: "120",
    code: "ĐH-0120",
    date: "2026-10-12T14:32:00",
    customer: "Nguyễn Văn A",
    storeId: "central",
    lines: [
      {
        productId: "p1",
        name: "Sản phẩm A",
        sku: "SKU-001",
        price: 150000,
        quantity: 2,
      },
    ],
    discount: 0,
    total: 300000,
    method: "cash",
    status: "completed",
    note: "",
  },
  {
    id: "119",
    code: "ĐH-0119",
    date: "2026-10-12T14:18:00",
    customer: "Trần Thị B",
    storeId: "central",
    lines: [
      {
        productId: "p2",
        name: "Sản phẩm B",
        sku: "SKU-002",
        price: 100000,
        quantity: 2,
      },
    ],
    discount: 0,
    total: 200000,
    method: "qr",
    status: "completed",
    note: "",
  },
  {
    id: "118",
    code: "ĐH-0118",
    date: "2026-10-11T13:50:00",
    customer: "Công ty C",
    storeId: "central",
    lines: [
      {
        productId: "p3",
        name: "Sản phẩm C",
        sku: "SKU-003",
        price: 200000,
        quantity: 6,
      },
    ],
    discount: 0,
    total: 1200000,
    method: "cash",
    status: "completed",
    note: "",
  },
];
export const INITIAL_STAFF: Staff[] = [
  {
    id: "NV-001",
    name: "Lê Văn B",
    email: "thungan@ragpos.demo",
    role: "cashier",
    storeId: "central",
    active: true,
  },
  {
    id: "NV-002",
    name: "Trần Thị C",
    email: "kho@ragpos.demo",
    role: "stock",
    storeId: "district1",
    active: true,
  },
  {
    id: "NV-003",
    name: "Nguyễn Văn D",
    email: "quanly@ragpos.demo",
    role: "manager",
    storeId: "central",
    active: true,
  },
];
export const INITIAL_TENANTS: Tenant[] = [
  {
    id: "RAGPOS-DEMO",
    name: "RagPOS Demo",
    owner: "Nguyễn Văn A",
    joined: "2026-10-05",
    status: "active",
  },
  {
    id: "HKD-002",
    name: "Gian hàng Minh An",
    owner: "Trần Minh An",
    joined: "2026-10-12",
    status: "pending",
  },
];
export const REPORT_RECORDS: ReportRecord[] = INITIAL_STORES.flatMap(
  (store, index) =>
    Array.from({ length: 31 }, (_, i) => {
      const revenue =
        [7, 10.5, 7.5, 14.5, 12, 18.5, 15.5][(i + 3) % 7] * 1000000;
      const factor = [1, 0.75, 0.55, 0.4][index];
      const discount =
        [500000, 0, 500000, 0, 500000, 0, 500000][(i + 3) % 7] * factor;
      return {
        date: `2026-10-${String(i + 1).padStart(2, "0")}`,
        storeId: store.id,
        orders: Math.round(
          [65, 80, 60, 110, 98, 151, 120][(i + 3) % 7] * factor,
        ),
        customers: Math.round(
          [77, 96, 73, 130, 117, 177, 142][(i + 3) % 7] * factor,
        ),
        gross: revenue * factor + discount,
        discount,
        refund: 0,
      };
    }),
);
