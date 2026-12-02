import { LawScreen } from "@/features/law/screen";
import { Access } from "@/components/access";
export const metadata = { title: "Tra cứu luật" };
export default function Page() {
  return (
    <Access permissions={["law.access"]}>
      <LawScreen />
    </Access>
  );
}
