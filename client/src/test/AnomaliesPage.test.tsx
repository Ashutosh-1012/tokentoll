import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { AnomaliesPage } from "@/features/anomalies/AnomaliesPage";
import { ToastProvider } from "@/components/ui";

describe("AnomaliesPage", () => {
  beforeEach(() => {
    sessionStorage.setItem("lgk_admin_token", "test-token");
    vi.restoreAllMocks();
  });

  it("displays detected anomaly alerts with attached auto-analysis", async () => {
    vi.spyOn(globalThis, "fetch").mockResolvedValue(
      new Response(
        JSON.stringify([
          {
            id: "a1",
            type: "ERROR_BURST",
            severity: "critical",
            summary: "5xx error rate 80% exceeded 20%",
            provider: "openai",
            windowStart: "2026-12-20T11:59:00Z",
            windowEnd: "2026-12-20T12:00:00Z",
            detectedAt: "2026-12-20T12:00:00Z",
            sampleCount: 12,
            metricValue: 0.8,
            threshold: 0.2,
            analysis: {
              summary: "Outage summary",
              probableCause: "Provider outage on openai",
              confidence: "high",
              evidence: [],
              recommendedActions: [],
            },
          },
        ]),
        { status: 200, headers: { "Content-Type": "application/json" } }
      )
    );

    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={qc}>
        <ToastProvider>
          <AnomaliesPage />
        </ToastProvider>
      </QueryClientProvider>
    );

    await waitFor(() => {
      expect(screen.getByText("5xx error rate 80% exceeded 20%")).toBeInTheDocument();
      expect(screen.getByText("Provider outage on openai")).toBeInTheDocument();
    });
  });
});
