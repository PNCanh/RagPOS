import { AccountScreen } from "@/features/management/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Hồ sơ tài khoản" };
export default function Page() {
  return (
    <Access roles={["OWNER", "MANAGER", "SALES_STAFF", "WAREHOUSE_STAFF", "SYSTEM_ADMIN"]}>
      <AccountScreen />
    </Access>
  );
}
