import { InvoiceDetailScreen } from "@/features/invoices/history";
import { Access } from "@/components/access";
export const metadata = { title: "Chi tiết hóa đơn" };
export default async function Page({
  params,
}: {
  params: Promise<{ id: string }>;
}) {
  const { id } = await params;
  return (
    <Access permissions={["sales.order.read.own", "sales.order.read.all", "sales.order.create"]}>
      <InvoiceDetailScreen id={id} />
    </Access>
  );
}
