import { ReturnsScreen } from "@/features/returns/screen";
import { Access } from "@/components/access";
export const metadata = { title: "Trả hàng" };
export default function Page() {
  return (
    <Access permissions={["sales.return.create", "sales.return.approve", "inventory.return.receive"]}>
      <ReturnsScreen />
    </Access>
  );
}
