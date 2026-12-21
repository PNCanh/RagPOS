import { StaffScreen } from "@/features/management/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Nhân sự" };
export default function Page() {
  return (
    <Access permissions={["staff.read"]} roles={["OWNER", "MANAGER"]}>
      <StaffScreen />
    </Access>
  );
}
