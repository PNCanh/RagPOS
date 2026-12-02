import { ChangePasswordScreen } from "@/features/auth/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Đổi mật khẩu" };
export default function Page() {
  return (
    <Access roles={["OWNER", "MANAGER", "SALES_STAFF", "WAREHOUSE_STAFF", "SYSTEM_ADMIN"]}>
      <ChangePasswordScreen />
    </Access>
  );
}
