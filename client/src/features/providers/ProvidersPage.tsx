import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { RotateCcw } from "lucide-react";
import { gatewayApi } from "@/lib/api";
import { queryKeys } from "@/lib/queryKeys";
import { extractErrorMessage, formatDateTime, formatPercent } from "@/lib/format";
import {
  Badge,
  Button,
  Card,
  ErrorBanner,
  LoadingSkeleton,
  PageHeader,
  statusToBadgeTone,
  useToast,
} from "@/components/ui";
import type { ProviderUpdateInput } from "@/types/api";

export function ProvidersPage() {
  const qc = useQueryClient();
  const { notify } = useToast();

  const providersQuery = useQuery({
    queryKey: queryKeys.providers,
    queryFn: gatewayApi.providers.list,
    refetchInterval: 10_000,
  });

  const healthQuery = useQuery({
    queryKey: queryKeys.providerHealth,
    queryFn: () => gatewayApi.providers.health(),
    refetchInterval: 10_000,
  });

  const invalidate = () => {
    void qc.invalidateQueries({ queryKey: queryKeys.providers });
    void qc.invalidateQueries({ queryKey: queryKeys.providerHealth });
  };

  const updateProvider = useMutation({
    mutationFn: ({ id, body }: { id: string; body: ProviderUpdateInput }) =>
      gatewayApi.providers.update(id, body),
    onSuccess: (updated) => {
      invalidate();
      notify(`Updated provider "${updated.id}"`, "success");
    },
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  const resetCircuit = useMutation({
    mutationFn: (id: string) => gatewayApi.providers.resetCircuit(id),
    onSuccess: (updated) => {
      invalidate();
      notify(`Reset circuit breaker for "${updated.id}"`, "success");
    },
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  const healthMap = new Map((healthQuery.data ?? []).map((h) => [h.provider, h]));

  const commitNumber = (
    id: string,
    field: "priority" | "costPer1kInput" | "costPer1kOutput",
    raw: string,
    current: number
  ) => {
    const next = Number(raw);
    if (Number.isNaN(next) || next < 0) {
      notify(`${field} must be a non-negative number`, "error");
      return;
    }
    if (next !== current) {
      updateProvider.mutate({ id, body: { [field]: next } });
    }
  };

  return (
    <div className="space-y-6">
      <PageHeader
        title="Providers & Health"
        description="Manage live circuit breakers, 1-minute error rates, token pricing, and priority order. Updates evict the server routing cache immediately."
      />

      {(providersQuery.error || healthQuery.error) && (
        <ErrorBanner message={extractErrorMessage(providersQuery.error ?? healthQuery.error)} />
      )}

      <Card className="overflow-x-auto p-0">
        {providersQuery.isLoading ? (
          <div className="p-5">
            <LoadingSkeleton rows={3} />
          </div>
        ) : (
          <table className="w-full min-w-[820px] text-left text-sm">
            <thead className="border-b border-borderSubtle text-xs uppercase text-slate-400">
              <tr>
                <th className="px-5 py-3">Provider</th>
                <th className="px-5 py-3">Priority</th>
                <th className="px-5 py-3">Input / 1K</th>
                <th className="px-5 py-3">Output / 1K</th>
                <th className="px-5 py-3">Circuit</th>
                <th className="px-5 py-3">Health</th>
                <th className="px-5 py-3">Error Rate</th>
                <th className="px-5 py-3">Last Check</th>
                <th className="px-5 py-3 text-right">Actions</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-borderSubtle">
              {(providersQuery.data ?? []).map((p) => {
                const h = healthMap.get(p.id);
                const circuitState = p.circuitState ?? "CLOSED";
                const healthState = h?.status ?? "UNKNOWN";
                const isDegraded = circuitState !== "CLOSED" || healthState === "DEGRADED" || healthState === "DOWN";
                return (
                  <tr key={p.id} className="hover:bg-surfaceAlt/50">
                    <td className="px-5 py-3">
                      <p className="font-medium text-white">{p.name}</p>
                      <p className="font-mono text-xs text-slate-400">{p.id}</p>
                      {h?.lastError && (
                        <p className="mt-0.5 max-w-[220px] truncate text-[11px] text-amber-300" title={h.lastError}>
                          {h.lastError}
                        </p>
                      )}
                    </td>
                    <td className="px-5 py-3">
                      <NumberCell
                        label={`${p.id} priority`}
                        value={p.priority}
                        className="w-20"
                        onCommit={(raw) => commitNumber(p.id, "priority", raw, p.priority)}
                      />
                    </td>
                    <td className="px-5 py-3">
                      <NumberCell
                        label={`${p.id} input cost`}
                        value={p.costPer1kInput ?? 0}
                        step="0.0001"
                        className="w-24 font-mono"
                        onCommit={(raw) =>
                          commitNumber(p.id, "costPer1kInput", raw, p.costPer1kInput ?? 0)
                        }
                      />
                    </td>
                    <td className="px-5 py-3">
                      <NumberCell
                        label={`${p.id} output cost`}
                        value={p.costPer1kOutput ?? 0}
                        step="0.0001"
                        className="w-24 font-mono"
                        onCommit={(raw) =>
                          commitNumber(p.id, "costPer1kOutput", raw, p.costPer1kOutput ?? 0)
                        }
                      />
                    </td>
                    <td className="px-5 py-3">
                      <Badge tone={statusToBadgeTone(circuitState)}>{circuitState}</Badge>
                    </td>
                    <td className="px-5 py-3">
                      <Badge tone={statusToBadgeTone(healthState)}>{healthState}</Badge>
                    </td>
                    <td className="px-5 py-3 text-xs">{formatPercent(h?.errorRate1m)}</td>
                    <td className="px-5 py-3 text-xs text-slate-400">
                      {formatDateTime(h?.lastCheckedAt)}
                    </td>
                    <td className="px-5 py-3 text-right">
                      <div className="inline-flex items-center gap-2">
                        <Button
                          size="sm"
                          variant={isDegraded ? "primary" : "ghost"}
                          disabled={resetCircuit.isPending}
                          title="Reset circuit breaker and clear 429 backoff"
                          aria-label={`Reset circuit for ${p.id}`}
                          onClick={() => resetCircuit.mutate(p.id)}
                        >
                          <RotateCcw className="h-3.5 w-3.5" />
                        </Button>
                        <Button
                          size="sm"
                          variant={p.enabled ? "secondary" : "primary"}
                          disabled={updateProvider.isPending}
                          onClick={() =>
                            updateProvider.mutate({ id: p.id, body: { enabled: !p.enabled } })
                          }
                        >
                          {p.enabled ? "Disable" : "Enable"}
                        </Button>
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
      </Card>
    </div>
  );
}

function NumberCell({
  label,
  value,
  step,
  className,
  onCommit,
}: {
  label: string;
  value: number;
  step?: string;
  className?: string;
  onCommit: (raw: string) => void;
}) {
  return (
    <input
      key={`${label}-${value}`}
      type="number"
      min="0"
      step={step}
      defaultValue={value}
      aria-label={label}
      onBlur={(e) => onCommit(e.target.value)}
      onKeyDown={(e) => {
        if (e.key === "Enter") {
          e.currentTarget.blur();
        }
      }}
      className={`rounded-md border border-borderSubtle bg-surfaceAlt px-2 py-1 text-xs text-white focus:border-brand focus:outline-none ${className ?? ""}`}
    />
  );
}
