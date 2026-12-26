import { apiFetch } from "./http";
import { buildWindowParams } from "./format";
import type {
  ActuatorHealth,
  AnomalyAlert,
  AnomalySimulationResponse,
  AnomalyType,
  ApiKeyCreatedView,
  ApiKeyView,
  AskResponse,
  CachePurgeResponse,
  CacheStats,
  DigestRunResponse,
  IncidentAnalysis,
  ProviderHealthView,
  ProviderUpdateInput,
  ProviderView,
  SystemInfo,
  TenantCreateInput,
  TenantUpdateInput,
  TenantView,
  UsageReport,
} from "@/types/api";

/**
 * Single typed facade for all Admin Plane endpoints.
 * UI components import from here instead of hardcoding HTTP paths.
 */
export const gatewayApi = {
  system: {
    health: () => apiFetch<ActuatorHealth>("/actuator/health"),
    info: () => apiFetch<SystemInfo>("/admin/system/info"),
    usageSummary: (hours: number, groupBy: "hour" | "day" = "hour") =>
      apiFetch<UsageReport>(`/admin/usage/summary?${buildWindowParams(hours, groupBy)}`),
  },

  tenants: {
    list: () => apiFetch<TenantView[]>("/admin/tenants"),
    create: (payload: TenantCreateInput) =>
      apiFetch<TenantView>("/admin/tenants", { method: "POST", body: JSON.stringify(payload) }),
    update: (id: string, payload: TenantUpdateInput) =>
      apiFetch<TenantView>(`/admin/tenants/${id}`, {
        method: "PATCH",
        body: JSON.stringify(payload),
      }),
    usage: (id: string, hours: number, groupBy: "hour" | "day") =>
      apiFetch<UsageReport>(`/admin/tenants/${id}/usage?${buildWindowParams(hours, groupBy)}`),
    listKeys: (tenantId: string) => apiFetch<ApiKeyView[]>(`/admin/tenants/${tenantId}/keys`),
    issueKey: (tenantId: string, label: string) =>
      apiFetch<ApiKeyCreatedView>(`/admin/tenants/${tenantId}/keys`, {
        method: "POST",
        body: JSON.stringify({ label }),
      }),
    revokeKey: (tenantId: string, keyId: string) =>
      apiFetch<void>(`/admin/tenants/${tenantId}/keys/${keyId}`, { method: "DELETE" }),
  },

  providers: {
    list: () => apiFetch<ProviderView[]>("/admin/providers"),
    health: (tokenOverride?: string) =>
      apiFetch<ProviderHealthView[]>("/admin/health/providers", { tokenOverride }),
    update: (id: string, body: ProviderUpdateInput) =>
      apiFetch<ProviderView>(`/admin/providers/${id}`, {
        method: "PATCH",
        body: JSON.stringify(body),
      }),
    resetCircuit: (id: string) =>
      apiFetch<ProviderView>(`/admin/providers/${id}/reset`, { method: "POST" }),
  },

  cache: {
    stats: () => apiFetch<CacheStats>("/admin/cache/stats"),
    purge: (tenantId?: string) => {
      const path = tenantId
        ? `/admin/cache?tenantId=${encodeURIComponent(tenantId)}`
        : "/admin/cache";
      return apiFetch<CachePurgeResponse>(path, { method: "DELETE" });
    },
  },

  incidents: {
    runDigest: () => apiFetch<DigestRunResponse>("/admin/incidents/digests/run", { method: "POST" }),
    analyze: (hours: number) => {
      const to = new Date();
      const from = new Date(to.getTime() - hours * 60 * 60 * 1000);
      return apiFetch<IncidentAnalysis>("/admin/incidents/analyze", {
        method: "POST",
        body: JSON.stringify({ from: from.toISOString(), to: to.toISOString() }),
      });
    },
    ask: (question: string) =>
      apiFetch<AskResponse>("/admin/incidents/ask", {
        method: "POST",
        body: JSON.stringify({ question }),
      }),
  },

  anomalies: {
    list: () => apiFetch<AnomalyAlert[]>("/admin/anomalies"),
    simulate: (type: AnomalyType, count: number) =>
      apiFetch<AnomalySimulationResponse>(
        `/admin/anomalies/simulate?type=${encodeURIComponent(type)}&count=${count}`,
        { method: "POST" }
      ),
    clear: () => apiFetch<{ status: string }>("/admin/anomalies", { method: "DELETE" }),
  },
};
