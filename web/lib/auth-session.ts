"use client";
import { useCallback, useEffect, useState } from "react";
import { ApiError, apiFetch } from "@/lib/api-client";
import type { AuthProfile } from "@/types/product-inventory";

export async function fetchSessionProfile(): Promise<AuthProfile> {
  return apiFetch<AuthProfile>("/api/auth/me");
}

export async function loginWithPassword(loginIdentifier: string, password: string): Promise<void> {
  await apiFetch("/api/auth/login", {
    method: "POST",
    body: { loginIdentifier, password },
    skipAuthRefresh: true,
  });
}

export async function logoutSession(): Promise<void> {
  await apiFetch("/api/auth/logout", {
    method: "POST",
    skipAuthRefresh: true,
    allowEmptyResponse: true,
  });
}

export function useAuthSession() {
  const [profile, setProfile] = useState<AuthProfile | null>(null);
  const [loading, setLoading] = useState(true);
  const [authError, setAuthError] = useState<string | null>(null);

  const reload = useCallback(async () => {
    setLoading(true);
    setAuthError(null);
    try {
      const me = await fetchSessionProfile();
      setProfile(me);
    } catch (err) {
      setProfile(null);
      if (err instanceof ApiError && err.status === 401) {
        setAuthError("Chưa có phiên đăng nhập hợp lệ.");
      } else if (err instanceof Error) {
        setAuthError(err.message);
      } else {
        setAuthError("Không thể kiểm tra phiên đăng nhập.");
      }
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    let active = true;
    fetchSessionProfile()
      .then((me) => {
        if (!active) return;
        setProfile(me);
        setAuthError(null);
      })
      .catch((err) => {
        if (!active) return;
        setProfile(null);
        if (err instanceof ApiError && err.status === 401) {
          setAuthError("Chưa có phiên đăng nhập hợp lệ.");
        } else if (err instanceof Error) {
          setAuthError(err.message);
        } else {
          setAuthError("Không thể kiểm tra phiên đăng nhập.");
        }
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, []);

  const hasPermission = useCallback(
    (perm: string) => Boolean(profile?.permissions?.includes(perm)),
    [profile],
  );

  const isOwner = profile?.role === "OWNER";

  return {
    profile,
    loading,
    authError,
    reload,
    isOwner,
    hasPermission,
  };
}
