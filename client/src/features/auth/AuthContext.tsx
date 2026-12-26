import { createContext, useCallback, useContext, useState, type ReactNode } from "react";
import { gatewayApi } from "@/lib/api";
import { getStoredAdminToken, setStoredAdminToken } from "@/lib/http";

interface AuthContextValue {
  token: string | null;
  isAuthenticated: boolean;
  login: (candidateToken: string) => Promise<void>;
  logout: () => void;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [token, setToken] = useState<string | null>(() => getStoredAdminToken());

  const login = useCallback(async (candidateToken: string) => {
    const trimmed = candidateToken.trim();
    if (!trimmed) {
      throw new Error("Admin token is required");
    }
    // Verify token against the protected admin plane before persisting it in sessionStorage
    await gatewayApi.providers.health(trimmed);
    setStoredAdminToken(trimmed);
    setToken(trimmed);
  }, []);

  const logout = useCallback(() => {
    setStoredAdminToken(null);
    setToken(null);
  }, []);

  return (
    <AuthContext.Provider value={{ token, isAuthenticated: Boolean(token), login, logout }}>
      {children}
    </AuthContext.Provider>
  );
}

// eslint-disable-next-line react-refresh/only-export-components
export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext);
  if (!ctx) {
    throw new Error("useAuth must be used within AuthProvider");
  }
  return ctx;
}
