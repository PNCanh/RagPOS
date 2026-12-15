import { NextResponse, type NextRequest } from "next/server";

export function proxy(request: NextRequest) {
  const { pathname, search } = request.nextUrl;
  let origin: string | undefined;

  if (pathname === "/api/auth" || pathname.startsWith("/api/auth/")) {
    origin = process.env.AUTH_SERVICE_URL || "http://127.0.0.1:8081";
  } else if (
    pathname === "/api/products" ||
    pathname.startsWith("/api/products/") ||
    pathname === "/api/categories" ||
    pathname.startsWith("/api/categories/")
  ) {
    origin = process.env.PRODUCT_SERVICE_URL || "http://127.0.0.1:8086";
  } else if (pathname === "/api/inventory" || pathname.startsWith("/api/inventory/")) {
    origin = process.env.INVENTORY_SERVICE_URL || "http://127.0.0.1:8082";
  }

  if (!origin) {
    return NextResponse.next();
  }

  const target = new URL(`${pathname}${search}`, origin);
  return NextResponse.rewrite(target);
}

export const config = {
  matcher: [
    "/api/auth/:path*",
    "/api/products",
    "/api/products/:path*",
    "/api/categories",
    "/api/categories/:path*",
    "/api/inventory/:path*",
  ],
};
