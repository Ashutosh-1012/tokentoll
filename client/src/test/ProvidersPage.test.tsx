import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ProvidersPage } from "@/features/providers/ProvidersPage";
import { ToastProvider } from "@/components/ui";

describe("ProvidersPage", () => {
  beforeEach(() => {
    sessionStorage.setItem("lgk_admin_token", "test-token");
    vi.restoreAllMocks();
  });

  it("matches backend ProviderHealthView.provider field cleanly (regression guard)", async () => {
    vi.spyOn(globalThis, "fetch").mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith("/admin/providers")) {
        return new Response(
          JSON.stringify([
            {
              id: "openai",
              name: "OpenAI",
              priority: 1,
              enabled: true,
              costPer1kInput: 0.0015,
              costPer1kOutput: 0.006,
              circuitState: "CLOSED",
            },
          ]),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response(
        JSON.stringify([
          {
            provider: "openai",
            status: "UP",
            circuitState: "CLOSED",
            errorRate1m: 0.02,
            lastCheckedAt: "2026-12-20T12:00:00Z",
          },
        ]),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    });

    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={qc}>
        <ToastProvider>
          <ProvidersPage />
        </ToastProvider>
      </QueryClientProvider>
    );

    await waitFor(() => {
      expect(screen.getByText("UP")).toBeInTheDocument();
    });
    expect(screen.queryByText("UNKNOWN")).not.toBeInTheDocument();
    expect(screen.getByText("2.0%")).toBeInTheDocument();
  });
});
