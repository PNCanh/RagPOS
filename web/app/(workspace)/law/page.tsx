import { Suspense } from "react";
import { LawScreen } from "@/features/law/screen";
import { Access } from "@/components/access";
export const metadata = { title: "Trợ lý RagPOS" };
export default function Page() {
  return (
    <Access permissions={["law.access"]}>
      <Suspense fallback={<p className="muted">Đang tải...</p>}>
        <LawScreen />
      </Suspense>
    </Access>
  );
}
