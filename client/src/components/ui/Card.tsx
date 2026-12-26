import clsx from "clsx";
import type { HTMLAttributes, ReactNode } from "react";
import { Link } from "react-router-dom";

interface CardProps extends HTMLAttributes<HTMLDivElement> {
  children: ReactNode;
}

export function Card({ className, children, ...props }: CardProps) {
  return (
    <div
      className={clsx("rounded-xl border border-borderSubtle bg-surface p-5", className)}
      {...props}
    >
      {children}
    </div>
  );
}

interface StatCardProps {
  label: string;
  value: string | number;
  subtext?: string;
  icon?: ReactNode;
  to?: string;
}

export function StatCard({ label, value, subtext, icon, to }: StatCardProps) {
  const inner = (
    <Card
      className={clsx(
        "flex items-start justify-between gap-4 transition-colors",
        to && "hover:border-brand/60 hover:bg-surfaceAlt/60"
      )}
    >
      <div className="min-w-0">
        <p className="text-xs font-semibold uppercase tracking-wide text-slate-400">{label}</p>
        <p className="mt-2 truncate text-2xl font-bold tracking-tight text-white">{value}</p>
        {subtext && <p className="mt-1 truncate text-xs text-slate-400">{subtext}</p>}
      </div>
      {icon && <div className="shrink-0 rounded-lg bg-brand-soft p-2.5 text-brand">{icon}</div>}
    </Card>
  );

  return to ? <Link to={to} className="block">{inner}</Link> : inner;
}
