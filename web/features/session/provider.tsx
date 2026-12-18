"use client";
import { usePathname, useRouter } from "next/navigation";
import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from "react";
import { api, ApiRequestError } from "@/lib/api";
import type { UserProfile } from "@/types/auth";

type SessionState = {
  /** `undefined` while the first `/api/auth/me` call is in flight. */
  user: UserProfile | null | undefined;
  loading: boolean;
  refresh: () => Promise<UserProfile | null>;
  setUser: (user: UserProfile | null) => void;
  logout: () => Promise<void>;
  hasPermission: (...codes: string[]) => boolean;
  notify: (message: string) => void;
};

const Context = createContext<SessionState | null>(null);

const PUBLIC_PREFIXES = ["/login", "/register", "/forgot-password", "/reset-password", "/pin", "/demo"];
const PUBLIC_AUTH_PREFIXES = ["/login", "/register", "/forgot-password", "/reset-password"];

export function SessionProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<UserProfile | null | undefined>(undefined);
  const [message, setMessage] = useState("");
  const pathname = usePathname();
  const router = useRouter();

  const refresh = useCallback(async () => {
    try {
      const me = await api.get<UserProfile>("/api/auth/me");
      setUser(me);
      return me;
    } catch (error) {
      if (error instanceof ApiRequestError && error.error.status !== 401) {
        setMessage(error.error.message);
      }
      setUser(null);
      return null;
    }
  }, []);

  useEffect(() => {
    const isPublic = pathname === "/" || PUBLIC_PREFIXES.some((p) => pathname.startsWith(p));
    let cancelled = false;
    api
      .get<UserProfile>("/api/auth/me")
      .then((me) => {
        if (!cancelled) setUser(me);
      })
      .catch((error: unknown) => {
        if (cancelled) return;
        if (error instanceof ApiRequestError && error.error.status !== 401) {
          setMessage(error.error.message);
        }
        setUser(null);
        // Public pages may still have a session (PIN screen, login redirect); only gate workspace routes.
        if (!isPublic) router.replace(`/login?next=${encodeURIComponent(pathname)}`);
      });
    return () => {
      cancelled = true;
    };
    // Re-check only when the route changes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pathname]);

  useEffect(() => {
    if (!user) return;
    const isPublicAuth =
      pathname === "/" ||
      PUBLIC_AUTH_PREFIXES.some((p) => pathname.startsWith(p)) ||
      pathname.startsWith("/demo");
    if (isPublicAuth) return;

    if (user.mustChangePassword && pathname !== "/account/change-password") {
      router.replace("/account/change-password");
      return;
    }
    if (
      !user.mustChangePassword &&
      user.mustSetupPin &&
      pathname !== "/setup-pin" &&
      pathname !== "/account/change-password" &&
      !pathname.startsWith("/pin")
    ) {
      router.replace("/setup-pin");
    }
  }, [user, pathname, router]);

  useEffect(() => {
    if (!message) return;
    const timer = setTimeout(() => setMessage(""), 4500);
    return () => clearTimeout(timer);
  }, [message]);

  const logout = useCallback(async () => {
    try {
      await api.post("/api/auth/logout", undefined, { noRefresh: true });
    } catch {
      // Cookies are cleared server-side on best effort; always leave the workspace.
    }
    setUser(null);
    router.replace("/login");
  }, [router]);

  const value = useMemo<SessionState>(
    () => ({
      user,
      loading: user === undefined,
      refresh,
      setUser,
      logout,
      hasPermission: (...codes) => !!user && codes.some((code) => user.permissions.includes(code)),
      notify: setMessage,
    }),
    [user, refresh, logout],
  );

  return (
    <Context.Provider value={value}>
      {children}
      {message && (
        <div role="status" className="toast">
          <span>{message}</span>
          <button aria-label="Đóng thông báo" onClick={() => setMessage("")}>
            ×
          </button>
        </div>
      )}
    </Context.Provider>
  );
}

export function useSession() {
  const context = useContext(Context);
  if (!context) throw new Error("SessionProvider is required");
  return context;
}
