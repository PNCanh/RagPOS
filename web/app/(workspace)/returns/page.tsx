import { ReturnsScreen } from "@/features/invoices/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Trả hàng" };
export default function Page() {
  return (
    <Access roles={["owner", "manager", "cashier", "stock"]}>
      <ReturnsScreen />
    </Access>
  );
}
