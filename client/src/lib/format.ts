export function formatNumber(value: number | undefined | null): string {
  if (value == null || Number.isNaN(value)) return "0";
  return new Intl.NumberFormat("en-US").format(value);
}

export function formatCost(value: number | undefined | null): string {
  if (value == null || Number.isNaN(value)) return "$0.0000";
  return `$${value.toFixed(4)}`;
}

export function formatDateTime(iso: string | undefined | null): string {
  if (!iso) return "—";
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toLocaleString(undefined, {
    month: "short",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });
}

export function formatPercent(ratio: number | undefined | null): string {
  if (ratio == null || Number.isNaN(ratio)) return "0.0%";
  return `${(ratio * 100).toFixed(1)}%`;
}

export function formatDurationSeconds(seconds: number | undefined | null): string {
  if (seconds == null || Number.isNaN(seconds)) return "—";
  if (seconds >= 3600 && seconds % 3600 === 0) return `${seconds / 3600}h`;
  if (seconds >= 60 && seconds % 60 === 0) return `${seconds / 60}m`;
  return `${seconds}s`;
}

export function buildWindowParams(hours: number, groupBy: "hour" | "day"): string {
  const to = new Date();
  const from = new Date(to.getTime() - hours * 60 * 60 * 1000);
  return new URLSearchParams({
    from: from.toISOString(),
    to: to.toISOString(),
    groupBy,
  }).toString();
}

export function extractErrorMessage(err: unknown): string {
  return err instanceof Error ? err.message : String(err);
}
