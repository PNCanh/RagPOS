import { NextResponse, type NextRequest } from "next/server";

const ACCESS_COOKIE = "ragpos_access_token";
const PUBLIC_PAGES = new Set([
  "/",
  "/login",
  "/register",
  "/forgot-password",
  "/reset-password",
  "/pin",
  "/demo",
]);

/**
 * Same-origin API proxy and login gate.
 * - /api/* is rewritten to the gateway (API_BASE_URL, read per request so Docker env works with standalone output).
 * - Workspace pages redirect to /login when the HttpOnly access cookie is absent.
 */
export function proxy(request: NextRequest) {
  const { pathname, search } = request.nextUrl;

  if (pathname.startsWith("/api/")) {
    const base = process.env.API_BASE_URL ?? "http://localhost:8080";
    return NextResponse.rewrite(new URL(`${pathname}${search}`, base));
  }

  const hasSession = request.cookies.has(ACCESS_COOKIE);
  if (!hasSession && !PUBLIC_PAGES.has(pathname)) {
    const login = request.nextUrl.clone();
    login.pathname = "/login";
    login.search = `?next=${encodeURIComponent(pathname)}`;
    return NextResponse.redirect(login);
  }
  return NextResponse.next();
}

export const config = {
  matcher: [
    "/api/:path*",
    "/((?!_next/static|_next/image|favicon.ico|icons/|fonts/).*)",
  ],
};
