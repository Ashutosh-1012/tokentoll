import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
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
import { CHART_TOOLTIP_STYLE, ErrorBanner, LoadingSkeleton, Modal } from "@/components/ui";
import type { TenantView } from "@/types/api";

type RangeKey = "24h" | "7d" | "30d";
const RANGE_CONFIG: Record<RangeKey, { hours: number; groupBy: "hour" | "day" }> = {
  "24h": { hours: 24, groupBy: "hour" },
  "7d": { hours: 24 * 7, groupBy: "day" },
  "30d": { hours: 24 * 30, groupBy: "day" },
};

export function TenantUsageModal({
  tenant,
  onClose,
}: {
  tenant: TenantView | null;
  onClose: () => void;
}) {
  const [range, setRange] = useState<RangeKey>("24h");
  const { hours, groupBy } = RANGE_CONFIG[range];

  const query = useQuery({
    queryKey: queryKeys.tenantUsage(tenant?.id, range),
    enabled: Boolean(tenant),
    queryFn: () => gatewayApi.tenants.usage(tenant!.id, hours, groupBy),
  });

  const totals = query.data?.totals;
  const chartData = (query.data?.buckets ?? []).map((b) => ({
    label: formatDateTime(b.start),
    requests: b.requests ?? 0,
    p95LatencyMs: b.p95LatencyMs ?? 0,
  }));

  return (
    <Modal
      open={Boolean(tenant)}
      title={`Usage & Cost Report — ${tenant?.name ?? ""}`}
      onClose={onClose}
    >
      <div className="space-y-4">
        <div className="flex items-center gap-2">
          {(["24h", "7d", "30d"] as RangeKey[]).map((key) => (
            <button
              key={key}
              type="button"
              onClick={() => setRange(key)}
              className={`rounded-md px-3 py-1 text-xs font-semibold ${
                range === key
                  ? "bg-brand text-white"
                  : "border border-borderSubtle bg-surfaceAlt text-slate-300 hover:text-white"
              }`}
            >
              Last {key}
            </button>
          ))}
        </div>

        {query.error && <ErrorBanner message={extractErrorMessage(query.error)} />}

        {query.isLoading ? (
          <LoadingSkeleton rows={4} />
        ) : (
          <>
            <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-3">
              <MetricMini label="Requests" value={formatNumber(totals?.requests)} />
              <MetricMini label="Input Tokens" value={formatNumber(totals?.inputTokens)} />
              <MetricMini label="Output Tokens" value={formatNumber(totals?.outputTokens)} />
              <MetricMini label="Cache Hit Ratio" value={formatPercent(totals?.cacheHitRatio)} />
              <MetricMini label="Failovers" value={formatNumber(totals?.failovers)} />
              <MetricMini label="Est. Cost" value={formatCost(totals?.estimatedCostUsd)} />
            </div>

            {chartData.length > 0 ? (
              <div className="grid gap-4">
                <div className="rounded-lg border border-borderSubtle bg-canvas p-3">
                  <p className="mb-2 text-[11px] font-semibold uppercase text-slate-400">
                    Requests Over Time
                  </p>
                  <div className="h-36 min-w-0">
                    <ResponsiveContainer width="100%" height={144} minWidth={0}>
                      <AreaChart data={chartData}>
                        <CartesianGrid strokeDasharray="3 3" stroke="#243252" />
                        <XAxis dataKey="label" hide />
                        <YAxis stroke="#94a3b8" fontSize={11} />
                        <Tooltip contentStyle={CHART_TOOLTIP_STYLE} />
                        <Area
                          type="monotone"
                          dataKey="requests"
                          stroke="#4f8cff"
                          fill="#4f8cff"
                          fillOpacity={0.25}
                        />
                      </AreaChart>
                    </ResponsiveContainer>
                  </div>
                </div>

                <div className="rounded-lg border border-borderSubtle bg-canvas p-3">
                  <p className="mb-2 text-[11px] font-semibold uppercase text-slate-400">
                    p95 Latency (ms)
                  </p>
                  <div className="h-32 min-w-0">
                    <ResponsiveContainer width="100%" height={128} minWidth={0}>
                      <BarChart data={chartData}>
                        <CartesianGrid strokeDasharray="3 3" stroke="#243252" />
                        <XAxis dataKey="label" hide />
                        <YAxis stroke="#94a3b8" fontSize={11} />
                        <Tooltip contentStyle={CHART_TOOLTIP_STYLE} />
                        <Bar dataKey="p95LatencyMs" fill="#22c55e" radius={[4, 4, 0, 0]} />
                      </BarChart>
                    </ResponsiveContainer>
                  </div>
                </div>
              </div>
            ) : (
              <p className="rounded-lg border border-dashed border-borderSubtle p-4 text-center text-xs text-slate-400">
                No request logs recorded for this tenant in the selected window.
              </p>
            )}
          </>
        )}
      </div>
    </Modal>
  );
}

function MetricMini({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-lg border border-borderSubtle bg-surfaceAlt px-3 py-2">
      <p className="text-[10px] font-semibold uppercase tracking-wide text-slate-400">{label}</p>
      <p className="mt-1 text-base font-bold text-white">{value}</p>
    </div>
  );
}
