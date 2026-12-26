import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Database, Sparkles, Trash2 } from "lucide-react";
import { useState } from "react";
import { gatewayApi } from "@/lib/api";
import { queryKeys } from "@/lib/queryKeys";
import { extractErrorMessage, formatDurationSeconds, formatNumber } from "@/lib/format";
import {
  Badge,
  Button,
  Card,
  ErrorBanner,
  Modal,
  PageHeader,
  Select,
  StatCard,
  useToast,
} from "@/components/ui";

export function CachePage() {
  const qc = useQueryClient();
  const { notify } = useToast();
  const [tenantId, setTenantId] = useState("");
  const [confirmOpen, setConfirmOpen] = useState(false);

  const statsQuery = useQuery({
    queryKey: queryKeys.cacheStats,
    queryFn: gatewayApi.cache.stats,
    refetchInterval: 10_000,
  });

  const tenantsQuery = useQuery({
    queryKey: queryKeys.tenants,
    queryFn: gatewayApi.tenants.list,
    retry: 0,
  });

  const purgeMutation = useMutation({
    mutationFn: (scopedTenantId?: string) => gatewayApi.cache.purge(scopedTenantId),
    onSuccess: (res) => {
      setConfirmOpen(false);
      void qc.invalidateQueries({ queryKey: queryKeys.cacheStats });
      notify(`Purged ${res.deleted} cache entries (scope: ${res.scope})`, "success");
    },
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  const stats = statsQuery.data;
  const tenants = tenantsQuery.data ?? [];
  const selectedTenantName = tenants.find((t) => t.id === tenantId)?.name;

  return (
    <div className="space-y-6">
      <PageHeader
        title="Semantic Cache"
        description="PostgreSQL + pgvector HNSW cosine cache with tenant isolation and live runtime policy."
        actions={
          stats?.enabled !== undefined && (
            <Badge tone={stats.enabled ? "success" : "warning"}>
              {stats.enabled ? "Cache Enabled" : "Cache Disabled"}
            </Badge>
          )
        }
      />

      {statsQuery.error && <ErrorBanner message={extractErrorMessage(statsQuery.error)} />}

      <div className="grid gap-4 sm:grid-cols-2">
        <StatCard
          label="Active Entries"
          value={formatNumber(stats?.activeEntries ?? 0)}
          subtext="Non-expired rows in semantic_cache"
          icon={<Database className="h-5 w-5" />}
        />
        <StatCard
          label="Cumulative Cache Hits"
          value={formatNumber(stats?.totalHits ?? 0)}
          subtext="Requests served without upstream LLM cost"
          icon={<Sparkles className="h-5 w-5" />}
        />
      </div>

      {stats?.similarityThreshold != null && (
        <Card>
          <h2 className="mb-3 text-sm font-semibold text-white">Live Cache Policy</h2>
          <div className="grid grid-cols-2 gap-3 sm:grid-cols-5">
            <PolicyItem label="Similarity" value={`≥ ${stats.similarityThreshold}`} />
            <PolicyItem label="Max Temp" value={`≤ ${stats.maxTemperature ?? "—"}`} />
            <PolicyItem label="TTL" value={formatDurationSeconds(stats.ttlSeconds)} />
            <PolicyItem label="PII Guard" value={stats.piiGuardEnabled ? "ON" : "OFF"} />
            <PolicyItem label="Embeddings" value={stats.embeddingProvider ?? "auto"} />
          </div>
        </Card>
      )}

      <Card className="space-y-4">
        <h2 className="text-base font-semibold text-white">Purge Entries</h2>
        <p className="text-xs text-slate-400">
          Select a tenant to purge only that tenant&apos;s entries, or keep &quot;All Tenants&quot;
          selected to flush the entire semantic cache.
        </p>
        <div className="flex flex-wrap items-center gap-3">
          <Select
            aria-label="Purge scope tenant"
            value={tenantId}
            onChange={(e) => setTenantId(e.target.value)}
            className="min-w-[260px] flex-1 text-xs"
          >
            <option value="">All Tenants (global purge)</option>
            {tenants.map((t) => (
              <option key={t.id} value={t.id}>
                {t.name} ({t.id.slice(0, 8)}…)
              </option>
            ))}
          </Select>
          <Button variant="danger" onClick={() => setConfirmOpen(true)}>
            <Trash2 className="h-4 w-4" />
            Purge Cache
          </Button>
        </div>
      </Card>

      <Modal open={confirmOpen} title="Confirm Cache Purge" onClose={() => setConfirmOpen(false)}>
        <p className="text-sm text-slate-300">
          {tenantId
            ? `Delete all semantic cache entries for tenant ${selectedTenantName ?? tenantId}?`
            : "Delete ALL semantic cache entries across every tenant?"}
        </p>
        <div className="mt-5 flex justify-end gap-2">
          <Button variant="secondary" onClick={() => setConfirmOpen(false)}>
            Cancel
          </Button>
          <Button
            variant="danger"
            disabled={purgeMutation.isPending}
            onClick={() => purgeMutation.mutate(tenantId || undefined)}
          >
            {purgeMutation.isPending ? "Purging..." : "Confirm Purge"}
          </Button>
        </div>
      </Modal>
    </div>
  );
}

function PolicyItem({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-lg border border-borderSubtle bg-surfaceAlt px-3 py-2">
      <p className="text-[10px] font-semibold uppercase tracking-wide text-slate-400">{label}</p>
      <p className="mt-1 font-mono text-xs font-semibold text-white">{value}</p>
    </div>
  );
}
