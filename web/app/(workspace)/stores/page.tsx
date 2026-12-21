import { StoresScreen } from "@/features/management/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Chi nhánh" };
export default function Page() {
  return (
    <Access roles={["OWNER"]}>
      <StoresScreen />
    </Access>
  );
}
