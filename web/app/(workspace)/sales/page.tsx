import { SalesScreen } from "@/features/sales/screen";
import { Access } from "@/components/access";
import { notFound } from "next/navigation";
export const metadata = { title: "Bán lẻ" };
export default async function Page({ searchParams }: { searchParams: Promise<{ orderId?: string }> }) {
  const { orderId } = await searchParams;
  if (orderId !== undefined && (typeof orderId !== "string" || !/^[\da-f-]{36}$/i.test(orderId))) notFound();
  return (
    <Access permissions={["sales.order.create"]}>
      <SalesScreen key={orderId} id={orderId} mockEnabled={process.env.PAYMENT_MOCK_ENABLED === "true"} />
    </Access>
  );
}
