import { InvoiceDetailScreen } from "@/features/invoices/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Chi tiết hóa đơn" };
export default async function Page({
  params,
}: {
  params: Promise<{ id: string }>;
}) {
  const { id } = await params;
  return (
    <Access permissions={["sales.order.create", "sales.order.read.all"]}>
      <InvoiceDetailScreen id={id} />
    </Access>
  );
}
