import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Copy, Trash2 } from "lucide-react";
import { useState } from "react";
import { gatewayApi } from "@/lib/api";
import { queryKeys } from "@/lib/queryKeys";
import { extractErrorMessage, formatDateTime } from "@/lib/format";
import {
  Badge,
  Button,
  Card,
  Input,
  LoadingSkeleton,
  statusToBadgeTone,
  useToast,
} from "@/components/ui";
import type { TenantView } from "@/types/api";

export function TenantKeysPanel({ tenant }: { tenant: TenantView }) {
  const qc = useQueryClient();
  const { notify } = useToast();
  const [label, setLabel] = useState("production-key");
  const [mintedKey, setMintedKey] = useState<string | null>(null);

  const keysQuery = useQuery({
    queryKey: queryKeys.tenantKeys(tenant.id),
    queryFn: () => gatewayApi.tenants.listKeys(tenant.id),
  });

  const issueKey = useMutation({
    mutationFn: (keyLabel: string) => gatewayApi.tenants.issueKey(tenant.id, keyLabel),
    onSuccess: (created) => {
      setMintedKey(created.key ?? null);
      setLabel("production-key");
      void qc.invalidateQueries({ queryKey: queryKeys.tenantKeys(tenant.id) });
      notify("API key issued — copy it now (shown once)", "success");
    },
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  const revokeKey = useMutation({
    mutationFn: (keyId: string) => gatewayApi.tenants.revokeKey(tenant.id, keyId),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: queryKeys.tenantKeys(tenant.id) });
      notify("API key revoked and evicted from cache", "info");
    },
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  return (
    <Card className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-base font-semibold text-white">API Keys — {tenant.name}</h2>
          <p className="font-mono text-xs text-slate-400">{tenant.id}</p>
        </div>
        <div className="flex items-center gap-2">
          <Input
            value={label}
            onChange={(e) => setLabel(e.target.value)}
            placeholder="Key label"
            className="w-48 py-1.5"
          />
          <Button
            size="sm"
            disabled={!label.trim() || issueKey.isPending}
            onClick={() => issueKey.mutate(label.trim())}
          >
            Issue Key
          </Button>
        </div>
      </div>

      {mintedKey && (
        <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-emerald-500/40 bg-emerald-500/10 p-3.5">
          <div>
            <p className="text-xs font-semibold text-emerald-300">
              Copy this API key now — it will never be shown again:
            </p>
            <p className="mt-1 break-all font-mono text-xs text-white">{mintedKey}</p>
          </div>
          <Button
            variant="secondary"
            size="sm"
            onClick={() => {
              void navigator.clipboard.writeText(mintedKey);
              notify("API key copied to clipboard", "success");
            }}
          >
            <Copy className="h-3.5 w-3.5" />
            Copy
          </Button>
        </div>
      )}

      {keysQuery.isLoading ? (
        <LoadingSkeleton rows={2} />
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full text-left text-sm">
            <thead className="border-b border-borderSubtle text-xs uppercase text-slate-400">
              <tr>
                <th className="px-3 py-2">Label</th>
                <th className="px-3 py-2">Prefix</th>
                <th className="px-3 py-2">Status</th>
                <th className="px-3 py-2">Created</th>
                <th className="px-3 py-2 text-right">Action</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-borderSubtle">
              {(keysQuery.data ?? []).map((k) => (
                <tr key={k.id}>
                  <td className="px-3 py-2.5 text-white">{k.label}</td>
                  <td className="px-3 py-2.5 font-mono text-xs text-slate-300">{k.prefix}</td>
                  <td className="px-3 py-2.5">
                    <Badge tone={statusToBadgeTone(k.active ? "ACTIVE" : "REVOKED")}>
                      {k.active ? "active" : "revoked"}
                    </Badge>
                  </td>
                  <td className="px-3 py-2.5 text-xs text-slate-400">
                    {formatDateTime(k.createdAt)}
                  </td>
                  <td className="px-3 py-2.5 text-right">
                    {k.active && (
                      <Button
                        variant="danger"
                        size="sm"
                        disabled={revokeKey.isPending}
                        onClick={() => revokeKey.mutate(k.id)}
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                        Revoke
                      </Button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  );
}
