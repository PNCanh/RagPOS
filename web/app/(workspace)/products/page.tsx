import { ProductsScreen } from "@/features/products/screen";
import { Access } from "@/components/access";
export const metadata = { title: "Sản phẩm" };
export default function Page() {
  return (
    <Access permissions={["product.manage", "sales.order.create", "inventory.read"]}>
      <ProductsScreen />
    </Access>
  );
}
