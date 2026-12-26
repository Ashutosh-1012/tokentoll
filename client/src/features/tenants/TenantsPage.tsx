import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { BarChart3, KeyRound, Pencil, Plus } from "lucide-react";
import { useState } from "react";
import { gatewayApi } from "@/lib/api";
import { queryKeys } from "@/lib/queryKeys";
import { extractErrorMessage, formatDateTime, formatNumber } from "@/lib/format";
import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  LoadingSkeleton,
  PageHeader,
  useToast,
} from "@/components/ui";
import type { TenantCreateInput, TenantUpdateInput, TenantView } from "@/types/api";
import { CreateTenantModal, EditTenantModal } from "./TenantFormModal";
import { TenantKeysPanel } from "./TenantKeysPanel";
import { TenantUsageModal } from "./TenantUsageModal";

export function TenantsPage() {
  const qc = useQueryClient();
  const { notify } = useToast();
  const [selectedTenant, setSelectedTenant] = useState<TenantView | null>(null);
  const [usageTenant, setUsageTenant] = useState<TenantView | null>(null);
  const [editingTenant, setEditingTenant] = useState<TenantView | null>(null);
  const [createOpen, setCreateOpen] = useState(false);

  const tenantsQuery = useQuery({
    queryKey: queryKeys.tenants,
    queryFn: gatewayApi.tenants.list,
  });

  const createTenant = useMutation({
    mutationFn: (payload: TenantCreateInput) => gatewayApi.tenants.create(payload),
    onSuccess: (created) => {
      void qc.invalidateQueries({ queryKey: queryKeys.tenants });
      setCreateOpen(false);
      notify(`Tenant "${created.name}" created`, "success");
    },
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  const updateTenant = useMutation({
    mutationFn: ({ id, payload }: { id: string; payload: TenantUpdateInput }) =>
      gatewayApi.tenants.update(id, payload),
    onSuccess: (updated) => {
      void qc.invalidateQueries({ queryKey: queryKeys.tenants });
      setEditingTenant(null);
      notify(`Updated limits for "${updated.name}"`, "success");
    },
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  const tenants = tenantsQuery.data ?? [];

  return (
    <div className="space-y-6">
      <PageHeader
        title="Tenants & API Keys"
        description="Manage per-tenant rate limits, monthly token budgets, usage reports, and CSPRNG API keys."
        actions={
          <Button onClick={() => setCreateOpen(true)}>
            <Plus className="h-4 w-4" />
            New Tenant
          </Button>
        }
      />

      {tenantsQuery.error && <ErrorBanner message={extractErrorMessage(tenantsQuery.error)} />}

      <Card className="overflow-x-auto p-0">
        {tenantsQuery.isLoading ? (
          <div className="p-5">
            <LoadingSkeleton rows={4} />
          </div>
        ) : tenants.length === 0 ? (
          <div className="p-6">
            <EmptyState
              title="No tenants found"
              description="Create your first tenant to issue API keys and configure RPM/TPM quotas."
            />
          </div>
        ) : (
          <table className="w-full min-w-[740px] text-left text-sm">
            <thead className="border-b border-borderSubtle text-xs uppercase text-slate-400">
              <tr>
                <th className="px-5 py-3">Name</th>
                <th className="px-5 py-3">Plan</th>
                <th className="px-5 py-3">RPM</th>
                <th className="px-5 py-3">TPM</th>
                <th className="px-5 py-3">Monthly Budget</th>
                <th className="px-5 py-3">Created</th>
                <th className="px-5 py-3 text-right">Actions</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-borderSubtle">
              {tenants.map((t) => (
                <tr key={t.id} className="hover:bg-surfaceAlt/50">
                  <td className="px-5 py-3 font-medium text-white">{t.name}</td>
                  <td className="px-5 py-3">
                    <Badge tone="info">{t.plan}</Badge>
                  </td>
                  <td className="px-5 py-3">{formatNumber(t.rpmLimit)}</td>
                  <td className="px-5 py-3">{formatNumber(t.tpmLimit)}</td>
                  <td className="px-5 py-3">{formatNumber(t.monthlyTokenBudget)}</td>
                  <td className="px-5 py-3 text-xs text-slate-400">
                    {formatDateTime(t.createdAt)}
                  </td>
                  <td className="px-5 py-3 text-right">
                    <div className="inline-flex items-center gap-2">
                      <Button variant="secondary" size="sm" onClick={() => setUsageTenant(t)}>
                        <BarChart3 className="h-3.5 w-3.5" />
                        Usage
                      </Button>
                      <Button variant="secondary" size="sm" onClick={() => setEditingTenant(t)}>
                        <Pencil className="h-3.5 w-3.5" />
                        Edit
                      </Button>
                      <Button variant="secondary" size="sm" onClick={() => setSelectedTenant(t)}>
                        <KeyRound className="h-3.5 w-3.5" />
                        Keys
                      </Button>
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Card>

      {selectedTenant && <TenantKeysPanel key={selectedTenant.id} tenant={selectedTenant} />}

      <CreateTenantModal
        open={createOpen}
        pending={createTenant.isPending}
        onClose={() => setCreateOpen(false)}
        onSubmit={(payload) => createTenant.mutate(payload)}
      />

      <EditTenantModal
        tenant={editingTenant}
        pending={updateTenant.isPending}
        onClose={() => setEditingTenant(null)}
        onSubmit={(id, payload) => updateTenant.mutate({ id, payload })}
      />

      <TenantUsageModal tenant={usageTenant} onClose={() => setUsageTenant(null)} />
    </div>
  );
}
