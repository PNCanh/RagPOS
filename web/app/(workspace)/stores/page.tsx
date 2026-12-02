import { StoresScreen } from "@/features/management/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Hộ kinh doanh" };
export default function Page() {
  return (
    <Access permissions={["staff.read"]}>
      <StoresScreen />
    </Access>
  );
}
