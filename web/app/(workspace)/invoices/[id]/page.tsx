import { InvoiceDetailScreen } from "@/features/invoices/screens";
import { Access } from "@/components/access";
import { notFound } from "next/navigation";
export const metadata = { title: "Chi tiết hóa đơn" };
export default async function Page({
  params,
}: {
  params: Promise<{ id: string }>;
}) {
  const { id } = await params;
  if (!/^[\da-f-]{36}$/i.test(id)) notFound();
  return (
    <Access permissions={["sales.order.read.own", "sales.order.read.all"]}>
      <InvoiceDetailScreen key={id} id={id} />
    </Access>
  );
}
