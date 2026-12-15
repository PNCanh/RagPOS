import { OverviewScreen } from "@/features/overview/screen";
import { Access } from "@/components/access";
export const metadata = { title: "Tổng quan" };
export default function Page() {
  return (
    <Access permissions={["staff.read", "report.view"]}>
      <OverviewScreen />
    </Access>
  );
}
