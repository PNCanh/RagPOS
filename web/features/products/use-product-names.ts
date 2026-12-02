"use client";
import { useEffect, useState } from "react";
import type { Product } from "@/types/product";
import { productApi } from "./api";

/** Resolves product ids to products for labelling rows that only carry a product_id (inventory, orders). */
export function useProductNames(ids: string[]): Record<string, Product> {
  const key = Array.from(new Set(ids)).sort().join(",");
  const [products, setProducts] = useState<Record<string, Product>>({});
  useEffect(() => {
    if (!key) return;
    let cancelled = false;
    productApi
      .byIds(key.split(","))
      .then((found) => {
        if (!cancelled) setProducts((previous) => ({ ...previous, ...found }));
      })
      .catch(() => {
        /* labels are a convenience; rows still render with ids */
      });
    return () => {
      cancelled = true;
    };
  }, [key]);
  return products;
}

export function productLabel(products: Record<string, Product>, productId: string): string {
  const product = products[productId];
  return product ? `${product.productName} · ${product.sku}` : productId.slice(0, 8).toUpperCase();
}
