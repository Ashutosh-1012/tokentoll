import clsx from "clsx";
import type { ReactNode } from "react";

export type BadgeTone = "success" | "warning" | "danger" | "info" | "neutral";

interface BadgeProps {
  tone?: BadgeTone;
  children: ReactNode;
  className?: string;
}

const toneStyles: Record<BadgeTone, string> = {
  success: "bg-emerald-500/15 text-emerald-300 border-emerald-500/30",
  warning: "bg-amber-500/15 text-amber-300 border-amber-500/30",
  danger: "bg-red-500/15 text-red-300 border-red-500/30",
  info: "bg-sky-500/15 text-sky-300 border-sky-500/30",
  neutral: "bg-slate-700/40 text-slate-300 border-slate-600/40",
};

export function Badge({ tone = "neutral", children, className }: BadgeProps) {
  return (
    <span
      className={clsx(
        "inline-flex items-center rounded-full border px-2.5 py-0.5 text-[11px] font-semibold uppercase tracking-wide",
        toneStyles[tone],
        className
      )}
    >
      {children}
    </span>
  );
}

// eslint-disable-next-line react-refresh/only-export-components
export function statusToBadgeTone(status: string): BadgeTone {
  const s = status.toUpperCase();
  if (s === "UP" || s === "CLOSED" || s === "ACTIVE" || s === "HIGH" || s === "HIT") {
    return "success";
  }
  if (s === "DEGRADED" || s === "HALF_OPEN" || s === "MEDIUM" || s === "WARNING" || s === "MISS") {
    return "warning";
  }
  if (s === "DOWN" || s === "OPEN" || s === "FORCED_OPEN" || s === "CRITICAL" || s === "REVOKED") {
    return "danger";
  }
  return "info";
}
