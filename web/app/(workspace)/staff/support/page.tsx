import { StaffScreen } from "@/features/management/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Hỗ trợ nhân viên" };
export default function Page() {
  return (
    <Access permissions={["staff.read"]}>
      <StaffScreen supportOnly />
    </Access>
  );
}
