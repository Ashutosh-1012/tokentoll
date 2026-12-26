import { useQuery } from "@tanstack/react-query";
import { AlertTriangle, Database, Server, Users } from "lucide-react";
import { Link } from "react-router-dom";
import {
  Area,
  AreaChart,
  Bar,
  BarChart,
  CartesianGrid,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";
import { gatewayApi } from "@/lib/api";
import { queryKeys } from "@/lib/queryKeys";
import {
  extractErrorMessage,
  formatCost,
  formatDateTime,
  formatNumber,
  formatPercent,
} from "@/lib/format";
import {
  Badge,
  Card,
  CHART_TOOLTIP_STYLE,
  ErrorBanner,
  LoadingSkeleton,
  PageHeader,
  StatCard,
  statusToBadgeTone,
} from "@/components/ui";

export function OverviewPage() {
  const tenantsQuery = useQuery({
    queryKey: queryKeys.tenants,
    queryFn: gatewayApi.tenants.list,
    refetchInterval: 15_000,
  });

  const healthQuery = useQuery({
    queryKey: queryKeys.providerHealth,
    queryFn: () => gatewayApi.providers.health(),
    refetchInterval: 10_000,
  });

  const cacheQuery = useQuery({
    queryKey: queryKeys.cacheStats,
    queryFn: gatewayApi.cache.stats,
    refetchInterval: 10_000,
  });

  const anomaliesQuery = useQuery({
    queryKey: queryKeys.anomalies,
    queryFn: gatewayApi.anomalies.list,
    refetchInterval: 10_000,
  });

  const usageQuery = useQuery({
    queryKey: queryKeys.usageSummary(24),
    queryFn: () => gatewayApi.system.usageSummary(24, "hour"),
    refetchInterval: 30_000,
    retry: 0,
  });

  const error =
    tenantsQuery.error || healthQuery.error || cacheQuery.error || anomaliesQuery.error;
  const loading =
    tenantsQuery.isLoading ||
    healthQuery.isLoading ||
    cacheQuery.isLoading ||
    anomaliesQuery.isLoading;

  const healthList = healthQuery.data ?? [];
  const upProviders = healthList.filter((p) => p.status === "UP").length;

  const providerChartData = healthList.map((p) => ({
    provider: p.provider,
    errorRatePct: Number(((p.errorRate1m ?? 0) * 100).toFixed(1)),
  }));

  const usageTotals = usageQuery.data?.totals;
  const trafficChartData = (usageQuery.data?.buckets ?? []).map((b) => ({
    label: formatDateTime(b.start),
    requests: b.requests ?? 0,
    p95LatencyMs: b.p95LatencyMs ?? 0,
  }));

  return (
    <div className="space-y-6">
      <PageHeader
        title="Overview"
        description="Live operational snapshot across tenants, upstream providers, semantic cache, traffic, and anomalies."
      />

      {error && <ErrorBanner message={extractErrorMessage(error)} />}

      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard
          to="/tenants"
          label="Active Tenants"
          value={formatNumber(tenantsQuery.data?.length ?? 0)}
          subtext="Isolated RPM / TPM / budgets"
          icon={<Users className="h-5 w-5" />}
        />
        <StatCard
          to="/providers"
          label="Healthy Providers"
          value={`${upProviders} / ${healthList.length}`}
          subtext="Live circuit-breaker rollup"
          icon={<Server className="h-5 w-5" />}
        />
        <StatCard
          to="/cache"
          label="Cached Entries"
          value={formatNumber(cacheQuery.data?.activeEntries ?? 0)}
          subtext={`${formatNumber(cacheQuery.data?.totalHits ?? 0)} cumulative hits`}
          icon={<Database className="h-5 w-5" />}
        />
        <StatCard
          to="/anomalies"
          label="Anomaly Alerts"
          value={formatNumber(anomaliesQuery.data?.length ?? 0)}
          subtext="Sliding-window alert buffer"
          icon={<AlertTriangle className="h-5 w-5" />}
        />
      </div>

      {usageTotals && (
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <MiniStat label="24h Requests" value={formatNumber(usageTotals.requests)} />
          <MiniStat label="24h Cache Hit Ratio" value={formatPercent(usageTotals.cacheHitRatio)} />
          <MiniStat label="24h Failovers" value={formatNumber(usageTotals.failovers)} />
          <MiniStat label="24h Est. Cost" value={formatCost(usageTotals.estimatedCostUsd)} />
        </div>
      )}

      {trafficChartData.length > 0 && (
        <Card>
          <h2 className="mb-4 text-sm font-semibold text-white">
            Gateway Traffic (Last 24 Hours)
          </h2>
          <div className="h-56 min-w-0">
            <ResponsiveContainer width="100%" height={224} minWidth={0}>
              <AreaChart data={trafficChartData}>
                <CartesianGrid strokeDasharray="3 3" stroke="#243252" />
                <XAxis dataKey="label" hide />
                <YAxis stroke="#94a3b8" fontSize={12} />
                <Tooltip contentStyle={CHART_TOOLTIP_STYLE} />
                <Area
                  type="monotone"
                  dataKey="requests"
                  name="Requests"
                  stroke="#4f8cff"
                  fill="#4f8cff"
                  fillOpacity={0.22}
                />
              </AreaChart>
            </ResponsiveContainer>
          </div>
        </Card>
      )}

      <div className="grid gap-6 lg:grid-cols-2">
        <Card>
          <h2 className="mb-4 text-sm font-semibold text-white">Provider Error Rate (1m %)</h2>
          {loading ? (
            <LoadingSkeleton rows={4} />
          ) : (
            <div className="h-64 min-w-0">
              <ResponsiveContainer width="100%" height={256} minWidth={0}>
                <BarChart data={providerChartData}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#243252" />
                  <XAxis dataKey="provider" stroke="#94a3b8" fontSize={12} />
                  <YAxis stroke="#94a3b8" fontSize={12} unit="%" domain={[0, 100]} />
                  <Tooltip contentStyle={CHART_TOOLTIP_STYLE} />
                  <Bar
                    dataKey="errorRatePct"
                    name="Error Rate %"
                    fill="#4f8cff"
                    radius={[6, 6, 0, 0]}
                  />
                </BarChart>
              </ResponsiveContainer>
            </div>
          )}
        </Card>

        <Card>
          <div className="mb-4 flex items-center justify-between">
            <h2 className="text-sm font-semibold text-white">Upstream Health Status</h2>
            <Link to="/providers" className="text-xs font-medium text-brand hover:underline">
              Manage →
            </Link>
          </div>
          {loading ? (
            <LoadingSkeleton rows={4} />
          ) : (
            <div className="space-y-3">
              {healthList.map((item) => (
                <Link
                  key={item.provider}
                  to="/providers"
                  className="flex items-center justify-between rounded-lg border border-borderSubtle bg-surfaceAlt px-4 py-3 transition-colors hover:border-brand/50"
                >
                  <div className="min-w-0 pr-3">
                    <p className="font-mono text-sm font-semibold text-white">{item.provider}</p>
                    <p className="truncate text-xs text-slate-400">
                      Error rate: {formatPercent(item.errorRate1m)}
                      {item.lastError ? ` • ${item.lastError}` : ""}
                    </p>
                  </div>
                  <div className="flex shrink-0 items-center gap-2">
                    <Badge tone={statusToBadgeTone(item.circuitState)}>{item.circuitState}</Badge>
                    <Badge tone={statusToBadgeTone(item.status)}>{item.status}</Badge>
                  </div>
                </Link>
              ))}
            </div>
          )}
        </Card>
      </div>
    </div>
  );
}

function MiniStat({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-xl border border-borderSubtle bg-surface px-4 py-3">
      <p className="text-[11px] font-semibold uppercase tracking-wide text-slate-400">{label}</p>
      <p className="mt-1 text-lg font-bold text-white">{value}</p>
    </div>
  );
}
