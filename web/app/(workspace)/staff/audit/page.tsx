import { AuditScreen } from "@/features/management/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Nhật ký bảo mật" };
export default function Page() {
  return (
    <Access permissions={["audit.view.tenant", "audit.view.system"]}>
      <AuditScreen />
    </Access>
  );
}
