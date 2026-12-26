import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { OverviewPage } from "@/features/overview/OverviewPage";

describe("OverviewPage", () => {
  beforeEach(() => {
    sessionStorage.setItem("lgk_admin_token", "test-token");
    vi.restoreAllMocks();
    // Recharts ResponsiveContainer relies on ResizeObserver
    globalThis.ResizeObserver = class {
      observe() {}
      unobserve() {}
      disconnect() {}
    };
  });

  it("renders KPI rollup, 24h usage totals, and provider health list", async () => {
    vi.spyOn(globalThis, "fetch").mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith("/admin/tenants")) {
        return new Response(
          JSON.stringify([
            {
              id: "t1",
              name: "demo",
              plan: "pro",
              rpmLimit: 60,
              tpmLimit: 40000,
              createdAt: "2026-12-20T00:00:00Z",
            },
          ]),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (url.endsWith("/admin/health/providers")) {
        return new Response(
          JSON.stringify([
            { provider: "mock", status: "UP", circuitState: "CLOSED", errorRate1m: 0 },
          ]),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (url.endsWith("/admin/cache/stats")) {
        return new Response(JSON.stringify({ activeEntries: 12, totalHits: 88 }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        });
      }
      if (url.includes("/admin/usage/summary")) {
        return new Response(
          JSON.stringify({
            totals: {
              requests: 42,
              inputTokens: 1000,
              outputTokens: 2000,
              cacheHitRatio: 0.25,
              failovers: 1,
              estimatedCostUsd: 0.1234,
            },
            buckets: [],
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response(JSON.stringify([]), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    });

    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <MemoryRouter>
        <QueryClientProvider client={qc}>
          <OverviewPage />
        </QueryClientProvider>
      </MemoryRouter>
    );

    await waitFor(() => {
      expect(screen.getByText("1 / 1")).toBeInTheDocument();
      expect(screen.getByText("12")).toBeInTheDocument();
      expect(screen.getByText("mock")).toBeInTheDocument();
      expect(screen.getByText("42")).toBeInTheDocument();
      expect(screen.getByText("25.0%")).toBeInTheDocument();
      expect(screen.getByText("$0.1234")).toBeInTheDocument();
    });
  });
});
