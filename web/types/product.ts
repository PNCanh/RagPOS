/** Shapes returned by product-service (`/api/products`, `/api/categories`). */
export type ProductStatus = "ACTIVE" | "DISCONTINUED";
export type CategoryStatus = "ACTIVE" | "INACTIVE";

export type Category = {
  categoryId: string;
  categoryName: string;
  status: CategoryStatus;
  updatedAt: string;
};

export type Product = {
  productId: string;
  categoryId: string | null;
  categoryName: string | null;
  sku: string;
  barcode: string | null;
  productName: string;
  unitCode: string;
  quantityScale: number;
  sellingPrice: number;
  currency: string;
  status: ProductStatus;
  updatedAt: string;
};

export type ProductInput = {
  sku: string;
  barcode?: string;
  productName: string;
  categoryId?: string | null;
  unitCode: string;
  quantityScale: number;
  sellingPrice: number;
};

export type ProductUpdate = Partial<Pick<Product, "barcode" | "productName" | "categoryId" | "sellingPrice" | "status">>;
