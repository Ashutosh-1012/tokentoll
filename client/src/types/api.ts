import type { components } from "./openapi";

type Schemas = components["schemas"];

// Core contracts derived directly from docs/openapi.yaml (prevents UI/backend drift)
export type TenantView = Schemas["Tenant"];
export type TenantCreateInput = Schemas["TenantCreate"];
export type TenantUpdateInput = Schemas["TenantUpdate"];
export type ApiKeyView = Schemas["ApiKey"];
export type ApiKeyCreatedView = Schemas["ApiKeyCreated"];
export type ProviderView = Schemas["Provider"];
export type ProviderUpdateInput = Schemas["ProviderUpdate"];
export type ProviderHealthView = Schemas["ProviderHealth"];
export type Citation = Schemas["Citation"];
export type IncidentAnalysis = Schemas["IncidentAnalysis"];
export type AskResponse = Schemas["AskResponse"];
export type UsageReport = Schemas["UsageReport"];
export type EmbeddingsResponse = Schemas["EmbeddingsResponse"];

export interface CacheStats {
  activeEntries: number;
  totalHits: number;
  enabled?: boolean;
  similarityThreshold?: number;
  maxTemperature?: number;
  ttlSeconds?: number;
  piiGuardEnabled?: boolean;
  embeddingProvider?: string;
}

export interface SystemInfo {
  routingStrategy: string;
  modelAliases: string[];
  cache: {
    enabled: boolean;
    similarityThreshold: number;
    maxTemperature: number;
    ttlSeconds: number;
    piiGuardEnabled: boolean;
    embeddingProvider: string;
    openaiEmbeddingModel: string;
    ollamaEmbeddingModel: string;
  };
  kafka: {
    enabled: boolean;
    windowSeconds: number;
    minSamples: number;
    errorRateThreshold: number;
    rateLimitThreshold: number;
    latencyP95ThresholdMs: number;
    costSpikeTokensThreshold: number;
    autoAnalyzeEnabled: boolean;
  };
  links: {
    swaggerUrl: string | null;
    grafanaUrl: string;
    prometheusUrl: string;
  };
}

export interface ActuatorHealth {
  status: string;
  components?: Record<string, { status: string }>;
}

export interface CachePurgeResponse {
  deleted: number;
  scope: "all" | "tenant";
  tenantId?: string;
}

export interface DigestRunResponse {
  created: boolean;
  referenceId: string;
  windowFrom: string;
  windowTo: string;
}

export type AnomalyType = "ERROR_BURST" | "RATE_LIMIT_STORM" | "LATENCY_SPIKE" | "COST_SPIKE";

export interface AnomalyAlert {
  id: string;
  type: AnomalyType;
  severity: "warning" | "critical" | string;
  summary: string;
  provider: string;
  windowStart: string;
  windowEnd: string;
  detectedAt: string;
  sampleCount: number;
  metricValue: number;
  threshold: number;
  analysis?: IncidentAnalysis | null;
}

export interface AnomalySimulationResponse {
  simulatedType: AnomalyType;
  eventsProcessed: number;
  alertsRaised: AnomalyAlert[];
}
