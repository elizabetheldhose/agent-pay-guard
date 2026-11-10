"use client";

import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
} from "react";
import { fetchMe, logout as logoutRequest, type User } from "@/lib/auth";

type AuthStatus = "loading" | "signedIn" | "guest" | "error";

interface AuthContextValue {
  status: AuthStatus;
  user: User | null;
  /** Re-reads GET /api/me. */
  refresh: () => Promise<User | null>;
  /** Applies a user returned by sign-in or a profile update without another request. */
  setUser: (user: User) => void;
  logout: () => Promise<void>;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function AuthProvider({ children }: { children: React.ReactNode }) {
  const [status, setStatus] = useState<AuthStatus>("loading");
  const [user, setUserState] = useState<User | null>(null);

  const apply = useCallback((next: User | null) => {
    setUserState(next);
    setStatus(next ? "signedIn" : "guest");
  }, []);

  const refresh = useCallback(async () => {
    try {
      const me = await fetchMe();
      apply(me);
      return me;
    } catch {
      setStatus("error");
      return null;
    }
  }, [apply]);

  useEffect(() => {
    let cancelled = false;
    fetchMe()
      .then((me) => {
        if (!cancelled) apply(me);
      })
      .catch(() => {
        if (!cancelled) setStatus("error");
      });
    return () => {
      cancelled = true;
    };
  }, [apply]);

  const logout = useCallback(async () => {
    await logoutRequest();
    apply(null);
  }, [apply]);

  const value = useMemo<AuthContextValue>(
    () => ({ status, user, refresh, setUser: apply, logout }),
    [status, user, refresh, apply, logout],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error("useAuth must be used inside <AuthProvider>.");
  }
  return context;
}
