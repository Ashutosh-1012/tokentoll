import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { PlaygroundPage } from "@/features/playground/PlaygroundPage";
import { ToastProvider } from "@/components/ui";

function renderPlayground() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <ToastProvider>
        <PlaygroundPage />
      </ToastProvider>
    </QueryClientProvider>
  );
}

describe("PlaygroundPage", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it("loads live model aliases and sends chat completion request", async () => {
    vi.spyOn(globalThis, "fetch").mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith("/admin/system/info")) {
        return new Response(
          JSON.stringify({
            routingStrategy: "cost",
            modelAliases: ["mock-only", "default-small"],
            cache: {
              enabled: true,
              similarityThreshold: 0.95,
              maxTemperature: 0.3,
              ttlSeconds: 3600,
              piiGuardEnabled: true,
              embeddingProvider: "auto",
              openaiEmbeddingModel: "text-embedding-3-small",
              ollamaEmbeddingModel: "nomic-embed-text",
            },
            kafka: {
              enabled: false,
              windowSeconds: 60,
              minSamples: 10,
              errorRateThreshold: 0.2,
              rateLimitThreshold: 0.3,
              latencyP95ThresholdMs: 2000,
              costSpikeTokensThreshold: 50000,
              autoAnalyzeEnabled: true,
            },
            links: { swaggerUrl: "/swagger-ui.html", grafanaUrl: "", prometheusUrl: "" },
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response(
        JSON.stringify({
          choices: [{ message: { role: "assistant", content: "Paris is the capital of France." } }],
        }),
        {
          status: 200,
          headers: {
            "Content-Type": "application/json",
            "X-Cache": "HIT",
            "X-Cache-Similarity": "0.9912",
            "X-Request-Id": "req_play_1",
            "X-Trace-Id": "trace_play_1",
          },
        }
      );
    });

    renderPlayground();
    const user = userEvent.setup();
    await user.type(screen.getByPlaceholderText("lgk_live_..."), "lgk_live_demo1234");
    await user.click(screen.getByRole("button", { name: /send request/i }));

    await waitFor(() => {
      expect(screen.getByText("Paris is the capital of France.")).toBeInTheDocument();
      expect(screen.getByText("X-Cache: HIT")).toBeInTheDocument();
      expect(screen.getByText("sim: 0.9912")).toBeInTheDocument();
    });
  });

  it("switches to embeddings mode and renders vector preview", async () => {
    vi.spyOn(globalThis, "fetch").mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith("/admin/system/info")) {
        return new Response(JSON.stringify({}), { status: 404 });
      }
      return new Response(
        JSON.stringify({
          object: "list",
          model: "text-embedding-3-small",
          data: [{ object: "embedding", index: 0, embedding: [0.1234, 0.5678, -0.25] }],
          usage: { prompt_tokens: 8, total_tokens: 8 },
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    });

    renderPlayground();
    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /^embeddings$/i }));
    await user.type(screen.getByPlaceholderText("lgk_live_..."), "lgk_live_demo1234");
    await user.click(screen.getByRole("button", { name: /generate embeddings/i }));

    await waitFor(() => {
      expect(screen.getByText(/1 vector\(s\)/i)).toBeInTheDocument();
      expect(screen.getByText(/0\.1234, 0\.5678, -0\.2500/)).toBeInTheDocument();
    });
  });
});
