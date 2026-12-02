import { InventoryScreen } from "@/features/inventory/screen";
import { Access } from "@/components/access";
export const metadata = { title: "Quản lý kho" };
export default function Page() {
  return (
    <Access permissions={["inventory.read"]}>
      <InventoryScreen />
    </Access>
  );
}
