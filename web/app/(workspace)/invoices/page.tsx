import { InvoicesScreen } from "@/features/invoices/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Hóa đơn" };
export default function Page() {
  return (
    <Access permissions={["sales.order.create", "sales.order.read.all"]}>
      <InvoicesScreen />
    </Access>
  );
}
