import { CustomersScreen } from "@/features/customers/screen";
import { Access } from "@/components/access";
export const metadata = { title: "Khách hàng" };
export default function Page() {
  return (
    <Access permissions={["customer.manage", "sales.order.create"]}>
      <CustomersScreen />
    </Access>
  );
}
