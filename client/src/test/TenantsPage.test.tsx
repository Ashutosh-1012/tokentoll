import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { TenantsPage } from "@/features/tenants/TenantsPage";
import { ToastProvider } from "@/components/ui";

describe("TenantsPage", () => {
  beforeEach(() => {
    sessionStorage.setItem("lgk_admin_token", "test-token");
    vi.restoreAllMocks();
  });

  it("edits tenant limits via PATCH and shows minted key using OpenAPI 'key' & 'prefix' fields", async () => {
    const fetchMock = vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? "GET";

      if (url.endsWith("/admin/tenants") && method === "GET") {
        return new Response(
          JSON.stringify([
            {
              id: "00000000-0000-0000-0000-000000000001",
              name: "demo-tenant",
              plan: "enterprise",
              rpmLimit: 120,
              tpmLimit: 100000,
              monthlyTokenBudget: 10000000,
              createdAt: "2026-12-20T00:00:00Z",
            },
          ]),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (url.endsWith("/admin/tenants/00000000-0000-0000-0000-000000000001") && method === "PATCH") {
        return new Response(
          JSON.stringify({
            id: "00000000-0000-0000-0000-000000000001",
            name: "demo-tenant",
            plan: "enterprise",
            rpmLimit: 240,
            tpmLimit: 100000,
            monthlyTokenBudget: 10000000,
            createdAt: "2026-12-20T00:00:00Z",
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (url.endsWith("/keys") && method === "GET") {
        return new Response(
          JSON.stringify([
            {
              id: "k1",
              tenantId: "00000000-0000-0000-0000-000000000001",
              label: "demo-key",
              prefix: "lgk_live_dem",
              active: true,
              createdAt: "2026-12-20T00:00:00Z",
            },
          ]),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (url.endsWith("/keys") && method === "POST") {
        return new Response(
          JSON.stringify({
            id: "k2",
            tenantId: "00000000-0000-0000-0000-000000000001",
            label: "production-key",
            prefix: "lgk_live_new",
            active: true,
            createdAt: "2026-12-20T00:00:00Z",
            key: "lgk_live_new_secret_value_123456",
          }),
          { status: 201, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response("{}", { status: 404 });
    });

    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={qc}>
        <ToastProvider>
          <TenantsPage />
        </ToastProvider>
      </QueryClientProvider>
    );

    await waitFor(() => expect(screen.getByText("demo-tenant")).toBeInTheDocument());

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /^edit$/i }));
    const rpmInput = screen.getByLabelText("RPM Limit");
    await user.clear(rpmInput);
    await user.type(rpmInput, "240");
    await user.click(screen.getByRole("button", { name: /save changes/i }));

    await waitFor(() => {
      expect(fetchMock).toHaveBeenCalledWith(
        "/admin/tenants/00000000-0000-0000-0000-000000000001",
        expect.objectContaining({ method: "PATCH" })
      );
    });

    await user.click(screen.getByRole("button", { name: /^keys$/i }));
    await waitFor(() => expect(screen.getByText("lgk_live_dem")).toBeInTheDocument());

    await user.click(screen.getByRole("button", { name: /issue key/i }));
    await waitFor(() => {
      expect(screen.getByText("lgk_live_new_secret_value_123456")).toBeInTheDocument();
    });
  });
});
