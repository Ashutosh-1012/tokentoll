import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { IncidentsPage } from "@/features/incidents/IncidentsPage";
import { ToastProvider } from "@/components/ui";

describe("IncidentsPage", () => {
  beforeEach(() => {
    sessionStorage.setItem("lgk_admin_token", "test-token");
    vi.restoreAllMocks();
  });

  it("runs window analysis and renders validated citations", async () => {
    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          summary: "5xx outage observed",
          probableCause: "Provider outage on openai",
          confidence: "high",
          evidence: [
            {
              type: "runbook",
              reference: "docs/runbooks/provider-outage.md#chunk-0",
              excerpt: "5xx outage",
            },
          ],
          recommendedActions: ["Inspect /admin/health/providers"],
          generatedAt: "2026-12-20T12:00:00Z",
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      )
    );

    const qc = new QueryClient();
    render(
      <QueryClientProvider client={qc}>
        <ToastProvider>
          <IncidentsPage />
        </ToastProvider>
      </QueryClientProvider>
    );

    await userEvent.setup().click(screen.getByRole("button", { name: /analyze window/i }));

    await waitFor(() => {
      expect(screen.getByText("Provider outage on openai")).toBeInTheDocument();
      expect(screen.getByText("docs/runbooks/provider-outage.md#chunk-0")).toBeInTheDocument();
    });
  });
});
