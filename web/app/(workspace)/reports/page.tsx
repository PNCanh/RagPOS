import { ReportsScreen } from "@/features/reports/screen";
import { Access } from "@/components/access";
export const metadata = { title: "Báo cáo" };
export default function Page() {
  return (
    <Access roles={["owner", "manager"]}>
      <ReportsScreen />
    </Access>
  );
}
