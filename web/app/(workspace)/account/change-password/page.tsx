import { ChangePasswordScreen } from "@/features/auth/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Đổi mật khẩu" };
export default function Page() {
  return (
    <Access roles={["owner", "manager", "cashier", "stock", "admin"]}>
      <ChangePasswordScreen />
    </Access>
  );
}
