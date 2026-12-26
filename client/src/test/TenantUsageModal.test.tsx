import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { TenantUsageModal } from "@/features/tenants/TenantUsageModal";

describe("TenantUsageModal", () => {
  beforeEach(() => {
    sessionStorage.setItem("lgk_admin_token", "test-token");
    vi.restoreAllMocks();
    globalThis.ResizeObserver = class {
      observe() {}
      unobserve() {}
      disconnect() {}
    };
  });

  it("loads and renders tenant usage totals and cost", async () => {
    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          tenantId: "t1",
          from: "2026-12-20T00:00:00Z",
          to: "2026-12-21T00:00:00Z",
          totals: {
            requests: 120,
            inputTokens: 4500,
            outputTokens: 2100,
            cacheHitRatio: 0.45,
            failovers: 2,
            estimatedCostUsd: 0.0123,
          },
          buckets: [{ start: "2026-12-20T12:00:00Z", requests: 120, tokens: 6600, p95LatencyMs: 85 }],
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      )
    );

    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={qc}>
        <TenantUsageModal
          tenant={{
            id: "t1",
            name: "acme",
            plan: "pro",
            rpmLimit: 60,
            tpmLimit: 40000,
            createdAt: "2026-12-20T00:00:00Z",
          }}
          onClose={() => {}}
        />
      </QueryClientProvider>
    );

    await waitFor(() => {
      expect(screen.getByText("120")).toBeInTheDocument();
      expect(screen.getByText("45.0%")).toBeInTheDocument();
      expect(screen.getByText("$0.0123")).toBeInTheDocument();
    });
  });
});
