import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Trash2, Zap } from "lucide-react";
import { useState } from "react";
import { gatewayApi } from "@/lib/api";
import { queryKeys } from "@/lib/queryKeys";
import { extractErrorMessage, formatDateTime } from "@/lib/format";
import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  Input,
  LoadingSkeleton,
  PageHeader,
  Select,
  statusToBadgeTone,
  useToast,
} from "@/components/ui";
import type { AnomalyType } from "@/types/api";

const ANOMALY_TYPES: AnomalyType[] = [
  "ERROR_BURST",
  "RATE_LIMIT_STORM",
  "LATENCY_SPIKE",
  "COST_SPIKE",
];

export function AnomaliesPage() {
  const qc = useQueryClient();
  const { notify } = useToast();
  const [simType, setSimType] = useState<AnomalyType>("ERROR_BURST");
  const [simCount, setSimCount] = useState(12);
  const [filter, setFilter] = useState<string>("ALL");

  const alertsQuery = useQuery({
    queryKey: queryKeys.anomalies,
    queryFn: gatewayApi.anomalies.list,
    refetchInterval: 8_000,
  });

  const infoQuery = useQuery({
    queryKey: queryKeys.systemInfo,
    queryFn: gatewayApi.system.info,
    staleTime: 60_000,
    retry: 0,
  });

  const simulate = useMutation({
    mutationFn: () => gatewayApi.anomalies.simulate(simType, Math.max(1, Math.min(100, simCount))),
    onSuccess: (res) => {
      void qc.invalidateQueries({ queryKey: queryKeys.anomalies });
      notify(
        `Processed ${res.eventsProcessed} synthetic events; raised ${res.alertsRaised.length} alert(s)`,
        "success"
      );
    },
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  const clearAlerts = useMutation({
    mutationFn: gatewayApi.anomalies.clear,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: queryKeys.anomalies });
      notify("Anomaly alert history cleared", "info");
    },
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  const kafka = infoQuery.data?.kafka;
  const alerts = (alertsQuery.data ?? []).filter((a) => filter === "ALL" || a.type === filter);

  return (
    <div className="space-y-6">
      <PageHeader
        title="Anomaly Alerts"
        description="Sliding-window detector with event-time watermarking and auto-triggered RAG incident analysis."
        actions={
          <>
            {kafka && (
              <Badge tone={kafka.enabled ? "success" : "neutral"}>
                {kafka.enabled ? "Kafka Stream Active" : "Kafka Disabled (Simulate Ready)"}
              </Badge>
            )}
            <Select
              value={simType}
              onChange={(e) => setSimType(e.target.value as AnomalyType)}
              aria-label="Simulation anomaly type"
              className="w-auto py-1.5 text-xs"
            >
              {ANOMALY_TYPES.map((t) => (
                <option key={t} value={t}>
                  {t}
                </option>
              ))}
            </Select>
            <Input
              type="number"
              min={1}
              max={100}
              value={simCount}
              onChange={(e) => setSimCount(Number(e.target.value) || 1)}
              aria-label="Simulation event count"
              className="w-16 py-1.5 text-xs"
            />
            <Button size="sm" disabled={simulate.isPending} onClick={() => simulate.mutate()}>
              <Zap className="h-3.5 w-3.5" />
              Simulate
            </Button>
            <Button
              variant="secondary"
              size="sm"
              disabled={clearAlerts.isPending}
              onClick={() => clearAlerts.mutate()}
            >
              <Trash2 className="h-3.5 w-3.5" />
              Clear
            </Button>
          </>
        }
      />

      {kafka && (
        <div className="flex flex-wrap gap-2 text-[11px] text-slate-400">
          <Badge tone="neutral">window: {kafka.windowSeconds}s</Badge>
          <Badge tone="neutral">min samples: {kafka.minSamples}</Badge>
          <Badge tone="neutral">err ≥ {(kafka.errorRateThreshold * 100).toFixed(0)}%</Badge>
          <Badge tone="neutral">429 ≥ {(kafka.rateLimitThreshold * 100).toFixed(0)}%</Badge>
          <Badge tone="neutral">p95 ≥ {kafka.latencyP95ThresholdMs}ms</Badge>
          <Badge tone="neutral">auto-analyze: {kafka.autoAnalyzeEnabled ? "ON" : "OFF"}</Badge>
        </div>
      )}

      <div className="flex flex-wrap gap-2">
        {["ALL", ...ANOMALY_TYPES].map((item) => (
          <Button
            key={item}
            size="sm"
            variant={filter === item ? "primary" : "secondary"}
            onClick={() => setFilter(item)}
          >
            {item}
          </Button>
        ))}
      </div>

      {alertsQuery.error && <ErrorBanner message={extractErrorMessage(alertsQuery.error)} />}

      {alertsQuery.isLoading ? (
        <LoadingSkeleton rows={3} />
      ) : alerts.length === 0 ? (
        <EmptyState
          title="No anomaly alerts"
          description="Use the Simulate button above or enable Kafka streaming to trigger sliding-window anomaly detection."
        />
      ) : (
        <div className="space-y-4">
          {alerts.map((alert) => (
            <Card key={alert.id} className="space-y-3">
              <div className="flex flex-wrap items-start justify-between gap-2">
                <div className="space-y-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <Badge tone={statusToBadgeTone(alert.severity)}>{alert.type}</Badge>
                    <Badge tone="neutral">{alert.provider}</Badge>
                    <span className="font-mono text-[11px] text-slate-400">
                      {alert.metricValue.toFixed(2)} / threshold {alert.threshold} ({alert.sampleCount} samples)
                    </span>
                  </div>
                  <p className="text-sm font-semibold text-white">{alert.summary}</p>
                </div>
                <span className="text-xs text-slate-400">{formatDateTime(alert.detectedAt)}</span>
              </div>

              {alert.analysis && (
                <div className="rounded-lg border border-borderSubtle bg-surfaceAlt p-3 text-xs">
                  <div className="mb-1 flex items-center gap-2">
                    <span className="font-semibold text-slate-200">Auto-Triggered Analysis</span>
                    <Badge tone={statusToBadgeTone(alert.analysis.confidence)}>
                      {alert.analysis.confidence}
                    </Badge>
                  </div>
                  <p className="text-slate-300">{alert.analysis.probableCause}</p>
                </div>
              )}
            </Card>
          ))}
        </div>
      )}
    </div>
  );
}
