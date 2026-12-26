import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { lazy, Suspense } from "react";
import { BrowserRouter, Navigate, Route, Routes } from "react-router-dom";
import { AppLayout } from "@/components/layout/AppLayout";
import { ErrorBoundary } from "@/components/layout/ErrorBoundary";
import { LoadingSkeleton, ToastProvider } from "@/components/ui";
import { AuthProvider } from "@/features/auth/AuthContext";
import { AuthGuard } from "@/features/auth/AuthGuard";

const LoginPage = lazy(() =>
  import("@/features/auth/LoginPage").then((m) => ({ default: m.LoginPage }))
);
const OverviewPage = lazy(() =>
  import("@/features/overview/OverviewPage").then((m) => ({ default: m.OverviewPage }))
);
const TenantsPage = lazy(() =>
  import("@/features/tenants/TenantsPage").then((m) => ({ default: m.TenantsPage }))
);
const ProvidersPage = lazy(() =>
  import("@/features/providers/ProvidersPage").then((m) => ({ default: m.ProvidersPage }))
);
const CachePage = lazy(() =>
  import("@/features/cache/CachePage").then((m) => ({ default: m.CachePage }))
);
const IncidentsPage = lazy(() =>
  import("@/features/incidents/IncidentsPage").then((m) => ({ default: m.IncidentsPage }))
);
const AnomaliesPage = lazy(() =>
  import("@/features/anomalies/AnomaliesPage").then((m) => ({ default: m.AnomaliesPage }))
);
const PlaygroundPage = lazy(() =>
  import("@/features/playground/PlaygroundPage").then((m) => ({ default: m.PlaygroundPage }))
);

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 5_000,
      retry: 1,
      refetchOnWindowFocus: false,
    },
  },
});

function PageLoader() {
  return (
    <div className="p-6">
      <LoadingSkeleton rows={5} />
    </div>
  );
}

export function App() {
  return (
    <ErrorBoundary>
      <QueryClientProvider client={queryClient}>
        <AuthProvider>
          <ToastProvider>
            <BrowserRouter>
              <Suspense fallback={<PageLoader />}>
                <Routes>
                  <Route path="/login" element={<LoginPage />} />
                  <Route
                    path="/*"
                    element={
                      <AuthGuard>
                        <AppLayout>
                          <Suspense fallback={<PageLoader />}>
                            <Routes>
                              <Route path="/overview" element={<OverviewPage />} />
                              <Route path="/tenants" element={<TenantsPage />} />
                              <Route path="/providers" element={<ProvidersPage />} />
                              <Route path="/cache" element={<CachePage />} />
                              <Route path="/incidents" element={<IncidentsPage />} />
                              <Route path="/anomalies" element={<AnomaliesPage />} />
                              <Route path="/playground" element={<PlaygroundPage />} />
                              <Route path="*" element={<Navigate to="/overview" replace />} />
                            </Routes>
                          </Suspense>
                        </AppLayout>
                      </AuthGuard>
                    }
                  />
                </Routes>
              </Suspense>
            </BrowserRouter>
          </ToastProvider>
        </AuthProvider>
      </QueryClientProvider>
    </ErrorBoundary>
  );
}
export default App;
