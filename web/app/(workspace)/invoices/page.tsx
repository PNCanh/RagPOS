import { Suspense } from "react";
import { InvoicesScreen } from "@/features/invoices/history";
import { Access } from "@/components/access";
export const metadata = { title: "Hóa đơn" };
export default function Page() {
  return (
    <Access permissions={["sales.order.read.own", "sales.order.read.all", "sales.order.create"]}>
      <Suspense fallback={<p className="muted">Đang tải...</p>}>
        <InvoicesScreen />
      </Suspense>
    </Access>
  );
}
