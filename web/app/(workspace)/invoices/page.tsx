import { InvoicesScreen } from "@/features/invoices/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Hóa đơn" };
export default function Page() {
  return (
    <Access roles={["owner", "manager", "cashier"]}>
      <InvoicesScreen />
    </Access>
  );
}
