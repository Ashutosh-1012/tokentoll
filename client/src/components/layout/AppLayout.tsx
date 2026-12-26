import { useQuery } from "@tanstack/react-query";
import {
  Activity,
  AlertTriangle,
  Database,
  ExternalLink,
  LayoutDashboard,
  LogOut,
  Menu,
  Play,
  Server,
  ShieldAlert,
  Users,
  X,
} from "lucide-react";
import { useState, type ReactNode } from "react";
import { NavLink } from "react-router-dom";
import clsx from "clsx";
import { gatewayApi } from "@/lib/api";
import { queryKeys } from "@/lib/queryKeys";
import { useAuth } from "@/features/auth/AuthContext";
import { Badge, Button } from "@/components/ui";

const NAV_ITEMS = [
  { to: "/overview", label: "Overview", icon: LayoutDashboard },
  { to: "/tenants", label: "Tenants & Keys", icon: Users },
  { to: "/providers", label: "Providers & Health", icon: Server },
  { to: "/cache", label: "Semantic Cache", icon: Database },
  { to: "/incidents", label: "Incident Analyzer", icon: ShieldAlert },
  { to: "/anomalies", label: "Anomaly Alerts", icon: AlertTriangle },
  { to: "/playground", label: "Playground", icon: Play },
];

export function AppLayout({ children }: { children: ReactNode }) {
  const { logout } = useAuth();
  const [mobileOpen, setMobileOpen] = useState(false);

  const healthQuery = useQuery({
    queryKey: queryKeys.health,
    queryFn: gatewayApi.system.health,
    refetchInterval: 15_000,
    retry: 0,
  });

  const infoQuery = useQuery({
    queryKey: queryKeys.systemInfo,
    queryFn: gatewayApi.system.info,
    staleTime: 60_000,
    retry: 0,
  });

  const backendUp = healthQuery.data?.status === "UP";
  const backendError = healthQuery.isError;
  const dbStatus = healthQuery.data?.components?.db?.status;
  const redisStatus = healthQuery.data?.components?.redis?.status;
  const links = infoQuery.data?.links;

  const externalLinks = [
    links?.swaggerUrl ? { href: links.swaggerUrl, label: "Swagger UI (OpenAPI)" } : null,
    links?.grafanaUrl ? { href: links.grafanaUrl, label: "Grafana Dashboards" } : null,
    links?.prometheusUrl ? { href: links.prometheusUrl, label: "Prometheus" } : null,
  ].filter((item): item is { href: string; label: string } => Boolean(item));

  const sidebarContent = (
    <div className="flex h-full flex-col">
      <div className="flex items-center gap-3 border-b border-borderSubtle px-5 py-4">
        <div className="rounded-lg bg-brand-soft p-2 text-brand">
          <Activity className="h-5 w-5" />
        </div>
        <div className="min-w-0">
          <p className="truncate text-sm font-bold text-white">LLM Gateway</p>
          <p className="text-[11px] text-slate-400">Admin Console</p>
        </div>
      </div>

      <nav className="flex-1 space-y-1 p-3" aria-label="Primary navigation">
        {NAV_ITEMS.map(({ to, label, icon: Icon }) => (
          <NavLink
            key={to}
            to={to}
            onClick={() => setMobileOpen(false)}
            className={({ isActive }) =>
              clsx(
                "flex items-center gap-3 rounded-lg px-3 py-2 text-sm font-medium transition-colors",
                isActive
                  ? "bg-brand text-white"
                  : "text-slate-300 hover:bg-surfaceAlt hover:text-white"
              )
            }
          >
            <Icon className="h-4 w-4 shrink-0" />
            <span>{label}</span>
          </NavLink>
        ))}
      </nav>

      <div className="space-y-1 border-t border-borderSubtle p-3">
        {externalLinks.length > 0 && (
          <>
            <p className="px-3 pb-1 text-[10px] font-semibold uppercase tracking-wider text-slate-500">
              Observability &amp; Docs
            </p>
            {externalLinks.map((link) => (
              <a
                key={link.label}
                href={link.href}
                target="_blank"
                rel="noreferrer"
                className="flex items-center justify-between rounded-lg px-3 py-1.5 text-xs text-slate-400 hover:bg-surfaceAlt hover:text-white"
              >
                <span>{link.label}</span>
                <ExternalLink className="h-3 w-3 opacity-60" />
              </a>
            ))}
          </>
        )}
        <div className="pt-2">
          <Button variant="ghost" className="w-full justify-start" onClick={logout}>
            <LogOut className="h-4 w-4" />
            Sign out
          </Button>
        </div>
      </div>
    </div>
  );

  return (
    <div className="flex min-h-screen bg-canvas">
      <aside className="hidden w-64 shrink-0 border-r border-borderSubtle bg-surface lg:block">
        {sidebarContent}
      </aside>

      {mobileOpen && (
        <div className="fixed inset-0 z-40 flex lg:hidden">
          <div className="fixed inset-0 bg-black/70" onClick={() => setMobileOpen(false)} />
          <aside className="relative z-50 w-64 border-r border-borderSubtle bg-surface">
            <button
              type="button"
              onClick={() => setMobileOpen(false)}
              className="absolute right-3 top-3 rounded-md p-1 text-slate-400 hover:text-white"
              aria-label="Close navigation menu"
            >
              <X className="h-5 w-5" />
            </button>
            {sidebarContent}
          </aside>
        </div>
      )}

      <div className="flex min-w-0 flex-1 flex-col">
        <header className="flex flex-wrap items-center justify-between gap-3 border-b border-borderSubtle bg-surface/80 px-4 py-3 backdrop-blur lg:px-8">
          <div className="flex items-center gap-3">
            <button
              type="button"
              onClick={() => setMobileOpen(true)}
              className="rounded-lg p-1.5 text-slate-300 hover:bg-surfaceAlt lg:hidden"
              aria-label="Open navigation menu"
            >
              <Menu className="h-5 w-5" />
            </button>
            <span className="text-xs font-medium uppercase tracking-wider text-slate-400">
              Control Plane
            </span>
            {infoQuery.data?.routingStrategy && (
              <Badge tone="info">route: {infoQuery.data.routingStrategy}</Badge>
            )}
          </div>

          <div className="flex items-center gap-2 text-xs">
            {dbStatus && (
              <span className="hidden rounded-full border border-borderSubtle bg-surfaceAlt px-2.5 py-0.5 text-[11px] text-slate-300 sm:inline">
                DB: {dbStatus}
              </span>
            )}
            {redisStatus && (
              <span className="hidden rounded-full border border-borderSubtle bg-surfaceAlt px-2.5 py-0.5 text-[11px] text-slate-300 sm:inline">
                Redis: {redisStatus}
              </span>
            )}
            <span
              className={clsx(
                "inline-flex items-center gap-2 rounded-full border px-2.5 py-0.5 text-[11px] font-medium",
                backendUp
                  ? "border-emerald-500/30 bg-emerald-500/10 text-emerald-300"
                  : backendError
                    ? "border-red-500/30 bg-red-500/10 text-red-300"
                    : "border-slate-600/40 bg-slate-700/30 text-slate-300"
              )}
            >
              <span
                className={clsx(
                  "h-1.5 w-1.5 rounded-full",
                  backendUp ? "bg-emerald-400" : backendError ? "bg-red-400" : "bg-slate-400"
                )}
              />
              {backendUp ? "Gateway UP" : backendError ? "Gateway Unreachable" : "Checking…"}
            </span>
          </div>
        </header>

        <main className="mx-auto w-full max-w-7xl flex-1 p-4 lg:p-8">{children}</main>
      </div>
    </div>
  );
}
