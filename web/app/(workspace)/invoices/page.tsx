import { InvoicesScreen } from "@/features/invoices/screens";
import { Access } from "@/components/access";
export const metadata = { title: "Hóa đơn" };
export default async function Page({ searchParams }: { searchParams: Promise<{ status?: string }> }) {
  const { status } = await searchParams;
  return (
    <Access permissions={["sales.order.read.own", "sales.order.read.all"]}>
      <InvoicesScreen key={status} initialStatus={status} />
    </Access>
  );
}
