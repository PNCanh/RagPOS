import { SalesScreen } from "@/features/sales/screen";
import { Access } from "@/components/access";
export const metadata = { title: "Bán lẻ" };
export default function Page() {
  return (
    <Access roles={["owner", "manager", "cashier"]}>
      <SalesScreen />
    </Access>
  );
}
