import { Access } from "@/components/access";
import { TenantAuditScreen } from "@/features/management/screens";

export const metadata = { title: "Nhật ký bảo mật" };

export default function Page() {
  return (
    <Access permissions={["audit.view.tenant"]} roles={["OWNER"]}>
      <TenantAuditScreen />
    </Access>
  );
}
