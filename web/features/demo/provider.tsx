"use client";
import {
  createContext,
  useContext,
  useEffect,
  useState,
  type ReactNode,
  type Dispatch,
  type SetStateAction,
} from "react";
import type {
  Order,
  Product,
  ReturnRequest,
  Role,
  Staff,
  Store,
  Tenant,
} from "@/types/ragpos";
import {
  INITIAL_ORDERS,
  INITIAL_PRODUCTS,
  INITIAL_STAFF,
  INITIAL_STORES,
  INITIAL_TENANTS,
} from "./data";
import { useSession } from "@/features/session/provider";
import type { RoleCode } from "@/types/auth";

/** Maps the backend role onto the legacy demo role used by screens not yet wired to an API. */
const DEMO_ROLE: Record<RoleCode, Role> = {
  SYSTEM_ADMIN: "admin",
  OWNER: "owner",
  MANAGER: "manager",
  SALES_STAFF: "cashier",
  WAREHOUSE_STAFF: "stock",
};
type DemoState = {
  role: Role;
  setRole: Dispatch<SetStateAction<Role>>;
  storeId: string;
  setStoreId: Dispatch<SetStateAction<string>>;
  products: Product[];
  setProducts: Dispatch<SetStateAction<Product[]>>;
  orders: Order[];
  setOrders: Dispatch<SetStateAction<Order[]>>;
  returns: ReturnRequest[];
  setReturns: Dispatch<SetStateAction<ReturnRequest[]>>;
  staff: Staff[];
  setStaff: Dispatch<SetStateAction<Staff[]>>;
  stores: Store[];
  setStores: Dispatch<SetStateAction<Store[]>>;
  tenants: Tenant[];
  setTenants: Dispatch<SetStateAction<Tenant[]>>;
  notify: (message: string) => void;
};
const Context = createContext<DemoState | null>(null);
export function DemoProvider({ children }: { children: ReactNode }) {
  const { user } = useSession();
  const [fallbackRole, setRole] = useState<Role>("owner");
  const role: Role = user ? DEMO_ROLE[user.role] : fallbackRole;
  const [storeId, setStoreId] = useState("central");
  const [products, setProducts] = useState(INITIAL_PRODUCTS);
  const [orders, setOrders] = useState(INITIAL_ORDERS);
  const [returns, setReturns] = useState<ReturnRequest[]>([]);
  const [staff, setStaff] = useState(INITIAL_STAFF);
  const [stores, setStores] = useState(INITIAL_STORES);
  const [tenants, setTenants] = useState(INITIAL_TENANTS);
  const [message, setMessage] = useState("");
  useEffect(() => {
    if (!message) return;
    const timer = setTimeout(() => setMessage(""), 4500);
    return () => clearTimeout(timer);
  }, [message]);
  function notify(text: string) {
    setMessage(text);
  }
  return (
    <Context.Provider
      value={{
        role,
        setRole,
        storeId,
        setStoreId,
        products,
        setProducts,
        orders,
        setOrders,
        returns,
        setReturns,
        staff,
        setStaff,
        stores,
        setStores,
        tenants,
        setTenants,
        notify,
      }}
    >
      {children}
      {message && (
        <div role="status" className="toast">
          <span>{message}</span>
          <button aria-label="Đóng thông báo" onClick={() => setMessage("")}>
            ×
          </button>
        </div>
      )}
    </Context.Provider>
  );
}
export function useDemo() {
  const context = useContext(Context);
  if (!context) throw new Error("DemoProvider is required");
  return context;
}
