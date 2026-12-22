import { NextResponse, type NextRequest } from "next/server";

const GATEWAY_PREFIXES = [
  "/api/auth",
  "/api/products",
  "/api/categories",
  "/api/inventory",
  "/api/orders",
  "/api/returns",
  "/api/law",
  "/api/knowledge",
  "/api/reports",
  "/api/customers",
] as const;

function matchesPrefix(pathname: string, prefixes: readonly string[]) {
  return prefixes.some((prefix) => pathname === prefix || pathname.startsWith(`${prefix}/`));
}

export function proxy(request: NextRequest) {
  const { pathname, search } = request.nextUrl;

  if (!matchesPrefix(pathname, GATEWAY_PREFIXES)) {
    return NextResponse.next();
  }

  const gatewayOrigin = process.env.API_GATEWAY_URL || "http://127.0.0.1:8080";
  const target = new URL(`${pathname}${search}`, gatewayOrigin);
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
    "/api/returns",
    "/api/returns/:path*",
    "/api/law/:path*",
    "/api/knowledge/:path*",
    "/api/reports/:path*",
    "/api/customers",
    "/api/customers/:path*",
  ],
};
