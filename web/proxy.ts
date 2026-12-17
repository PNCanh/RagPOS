import { NextResponse, type NextRequest } from "next/server";

function matchesPrefix(pathname: string, ...prefixes: string[]) {
  return prefixes.some((prefix) => pathname === prefix || pathname.startsWith(`${prefix}/`));
}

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
  } else if (matchesPrefix(pathname, "/api/orders", "/api/returns")) {
    origin = process.env.ORDER_SERVICE_URL || "http://127.0.0.1:8083";
  } else if (process.env.PAYMENT_MOCK_ENABLED === "true" && request.method === "POST" &&
    /^\/api\/payments\/[\da-f-]{36}\/mock\/confirm$/i.test(pathname)) {
    origin = process.env.PAYMENT_SERVICE_URL || "http://127.0.0.1:8088";
  } else if (matchesPrefix(pathname, "/api/law")) {
    origin = process.env.RAG_SERVICE_URL || "http://127.0.0.1:8084";
  } else if (matchesPrefix(pathname, "/api/reports")) {
    origin = process.env.REPORT_SERVICE_URL || "http://127.0.0.1:8085";
  } else if (matchesPrefix(pathname, "/api/customers")) {
    origin = process.env.CUSTOMER_SERVICE_URL || "http://127.0.0.1:8087";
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
    "/api/orders",
    "/api/orders/:path*",
    "/api/payments/:paymentId/mock/confirm",
    "/api/returns",
    "/api/returns/:path*",
    "/api/law/:path*",
    "/api/reports/:path*",
    "/api/customers",
    "/api/customers/:path*",
  ],
};
