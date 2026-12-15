import { AdminScreen } from "@/features/management/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Quản trị hệ thống" };
export default function Page() {
  return (
    <Access roles={["SYSTEM_ADMIN"]}>
      <AdminScreen />
    </Access>
  );
}
