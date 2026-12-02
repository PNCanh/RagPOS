import { ReturnsScreen } from "@/features/invoices/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Trả hàng" };
export default function Page() {
  return (
    <Access permissions={["sales.return.create", "sales.return.approve", "inventory.return.receive"]}>
      <ReturnsScreen />
    </Access>
  );
}
