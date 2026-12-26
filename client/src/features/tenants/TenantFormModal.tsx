import { zodResolver } from "@hookform/resolvers/zod";
import { useEffect } from "react";
import { useForm } from "react-hook-form";
import { z } from "zod";
import { Button, Field, Input, Modal, Select } from "@/components/ui";
import type { TenantCreateInput, TenantUpdateInput, TenantView } from "@/types/api";

const planEnum = z.enum(["free", "pro", "enterprise"]);

const tenantCreateSchema = z.object({
  name: z.string().min(2, "Name must be at least 2 characters").max(64),
  plan: planEnum,
  rpmLimit: z.coerce.number().int().min(1, "Must be at least 1"),
  tpmLimit: z.coerce.number().int().min(100, "Must be at least 100"),
  monthlyTokenBudget: z.coerce.number().int().min(1000, "Must be at least 1,000"),
});

const tenantEditSchema = tenantCreateSchema.omit({ name: true });

const normalizePlan = (plan?: string): "free" | "pro" | "enterprise" =>
  plan === "free" || plan === "enterprise" ? plan : "pro";

export function CreateTenantModal({
  open,
  pending,
  onClose,
  onSubmit,
}: {
  open: boolean;
  pending: boolean;
  onClose: () => void;
  onSubmit: (payload: TenantCreateInput) => void;
}) {
  const form = useForm<TenantCreateInput>({
    resolver: zodResolver(tenantCreateSchema),
    defaultValues: {
      name: "",
      plan: "pro",
      rpmLimit: 60,
      tpmLimit: 40_000,
      monthlyTokenBudget: 1_000_000,
    },
  });

  useEffect(() => {
    if (!open) form.reset();
  }, [open, form]);

  return (
    <Modal open={open} title="Create Tenant" onClose={onClose}>
      <form onSubmit={form.handleSubmit(onSubmit)} className="space-y-4">
        <Field label="Tenant Name" error={form.formState.errors.name?.message}>
          <Input {...form.register("name")} placeholder="e.g. acme-prod" />
        </Field>
        <div className="grid grid-cols-2 gap-3">
          <Field label="Plan" error={form.formState.errors.plan?.message}>
            <Select {...form.register("plan")}>
              <option value="free">free</option>
              <option value="pro">pro</option>
              <option value="enterprise">enterprise</option>
            </Select>
          </Field>
          <Field label="RPM Limit" error={form.formState.errors.rpmLimit?.message}>
            <Input type="number" {...form.register("rpmLimit")} />
          </Field>
          <Field label="TPM Limit" error={form.formState.errors.tpmLimit?.message}>
            <Input type="number" {...form.register("tpmLimit")} />
          </Field>
          <Field
            label="Monthly Token Budget"
            error={form.formState.errors.monthlyTokenBudget?.message}
          >
            <Input type="number" {...form.register("monthlyTokenBudget")} />
          </Field>
        </div>
        <div className="flex justify-end gap-2 pt-2">
          <Button variant="secondary" onClick={onClose}>
            Cancel
          </Button>
          <Button type="submit" disabled={pending}>
            {pending ? "Creating..." : "Create Tenant"}
          </Button>
        </div>
      </form>
    </Modal>
  );
}

export function EditTenantModal({
  tenant,
  pending,
  onClose,
  onSubmit,
}: {
  tenant: TenantView | null;
  pending: boolean;
  onClose: () => void;
  onSubmit: (id: string, payload: TenantUpdateInput) => void;
}) {
  const form = useForm<z.infer<typeof tenantEditSchema>>({
    resolver: zodResolver(tenantEditSchema),
    defaultValues: {
      plan: "pro",
      rpmLimit: 60,
      tpmLimit: 40_000,
      monthlyTokenBudget: 1_000_000,
    },
  });

  useEffect(() => {
    if (!tenant) return;
    form.reset({
      plan: normalizePlan(tenant.plan),
      rpmLimit: tenant.rpmLimit,
      tpmLimit: tenant.tpmLimit,
      monthlyTokenBudget: tenant.monthlyTokenBudget ?? 1_000_000,
    });
  }, [tenant, form]);

  return (
    <Modal
      open={Boolean(tenant)}
      title={`Edit Tenant — ${tenant?.name ?? ""}`}
      onClose={onClose}
    >
      <form
        onSubmit={form.handleSubmit((data) => {
          if (tenant) onSubmit(tenant.id, data);
        })}
        className="space-y-4"
      >
        <div className="grid grid-cols-2 gap-3">
          <Field label="Plan" htmlFor="edit-plan" error={form.formState.errors.plan?.message}>
            <Select id="edit-plan" {...form.register("plan")}>
              <option value="free">free</option>
              <option value="pro">pro</option>
              <option value="enterprise">enterprise</option>
            </Select>
          </Field>
          <Field
            label="RPM Limit"
            htmlFor="edit-rpm"
            error={form.formState.errors.rpmLimit?.message}
          >
            <Input id="edit-rpm" type="number" {...form.register("rpmLimit")} />
          </Field>
          <Field
            label="TPM Limit"
            htmlFor="edit-tpm"
            error={form.formState.errors.tpmLimit?.message}
          >
            <Input id="edit-tpm" type="number" {...form.register("tpmLimit")} />
          </Field>
          <Field
            label="Monthly Token Budget"
            htmlFor="edit-budget"
            error={form.formState.errors.monthlyTokenBudget?.message}
          >
            <Input id="edit-budget" type="number" {...form.register("monthlyTokenBudget")} />
          </Field>
        </div>
        <div className="flex justify-end gap-2 pt-2">
          <Button variant="secondary" onClick={onClose}>
            Cancel
          </Button>
          <Button type="submit" disabled={pending}>
            {pending ? "Saving..." : "Save Changes"}
          </Button>
        </div>
      </form>
    </Modal>
  );
}
