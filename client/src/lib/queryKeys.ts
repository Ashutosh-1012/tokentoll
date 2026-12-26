export const queryKeys = {
  health: ["actuator-health"] as const,
  systemInfo: ["system-info"] as const,
  usageSummary: (hours: number) => ["usage-summary", hours] as const,
  tenants: ["tenants"] as const,
  tenantKeys: (tenantId?: string) => ["tenant-keys", tenantId] as const,
  tenantUsage: (tenantId: string | undefined, range: string) =>
    ["tenant-usage", tenantId, range] as const,
  providers: ["providers"] as const,
  providerHealth: ["provider-health"] as const,
  cacheStats: ["cache-stats"] as const,
  anomalies: ["anomalies"] as const,
};
