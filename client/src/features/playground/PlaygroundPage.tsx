import { useQuery } from "@tanstack/react-query";
import { Copy, Play } from "lucide-react";
import { useEffect, useState, type FormEvent } from "react";
import { gatewayApi } from "@/lib/api";
import { queryKeys } from "@/lib/queryKeys";
import { extractErrorMessage } from "@/lib/format";
import {
  Badge,
  Button,
  Card,
  ErrorBanner,
  Field,
  Input,
  PageHeader,
  Select,
  statusToBadgeTone,
  Textarea,
  useToast,
} from "@/components/ui";
import type { EmbeddingsResponse } from "@/types/api";
import {
  runChatRequest,
  runEmbeddingsRequest,
  type PlaygroundMeta,
} from "./playgroundClient";

type PlaygroundMode = "chat" | "embeddings";
const FALLBACK_MODELS = ["mock-only", "default-small", "default-large"];

export function PlaygroundPage() {
  const { notify } = useToast();
  const infoQuery = useQuery({
    queryKey: queryKeys.systemInfo,
    queryFn: gatewayApi.system.info,
    staleTime: 60_000,
    retry: 0,
  });

  const models = infoQuery.data?.modelAliases?.length
    ? infoQuery.data.modelAliases
    : FALLBACK_MODELS;

  const [mode, setMode] = useState<PlaygroundMode>("chat");
  const [tenantApiKey, setTenantApiKey] = useState("");
  const [model, setModel] = useState("mock-only");
  const [routingStrategy, setRoutingStrategy] = useState<"priority" | "cost">("priority");
  const [temperature, setTemperature] = useState(0);
  const [stream, setStream] = useState(false);
  const [noCache, setNoCache] = useState(false);
  const [idempotencyKey, setIdempotencyKey] = useState("");
  const [prompt, setPrompt] = useState("What is the capital of France?");

  const [embedModel, setEmbedModel] = useState("text-embedding-3-small");
  const [embedInput, setEmbedInput] = useState(
    "Explain circuit breakers\nHow does Redis Lua work?"
  );
  const [embedResult, setEmbedResult] = useState<EmbeddingsResponse | null>(null);

  const [running, setRunning] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [output, setOutput] = useState("");
  const [rawOutput, setRawOutput] = useState("");
  const [showRaw, setShowRaw] = useState(false);
  const [meta, setMeta] = useState<PlaygroundMeta | null>(null);

  useEffect(() => {
    const info = infoQuery.data;
    if (!info) return;
    if (info.routingStrategy === "cost" || info.routingStrategy === "priority") {
      setRoutingStrategy(info.routingStrategy);
    }
    if (info.cache?.openaiEmbeddingModel) {
      setEmbedModel(info.cache.openaiEmbeddingModel);
    }
    if (info.modelAliases?.length && !info.modelAliases.includes(model)) {
      setModel(info.modelAliases[0]);
    }
  }, [infoQuery.data, model]);

  const handleRun = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setOutput("");
    setRawOutput("");
    setEmbedResult(null);
    setMeta(null);

    if (!tenantApiKey.trim()) {
      setError("Enter a tenant API key (lgk_live_...) to call data-plane endpoints.");
      return;
    }

    setRunning(true);
    try {
      if (mode === "embeddings") {
        const res = await runEmbeddingsRequest(tenantApiKey, embedModel, embedInput);
        setMeta(res.meta);
        if (res.error) setError(res.error);
        else setEmbedResult(res.result ?? null);
        return;
      }

      const res = await runChatRequest({
        apiKey: tenantApiKey,
        model,
        routingStrategy,
        temperature,
        stream,
        noCache,
        idempotencyKey,
        prompt,
        onChunk: (parsed, raw) => {
          setOutput(parsed);
          setRawOutput(raw);
        },
      });
      setMeta(res.meta);
      if (res.error) setError(res.error);
      else {
        setOutput(res.text ?? "");
        setRawOutput(res.raw ?? "");
      }
    } catch (err) {
      setError(extractErrorMessage(err));
    } finally {
      setRunning(false);
    }
  };

  return (
    <div className="space-y-6">
      <PageHeader
        title="Gateway Playground"
        description="Test chat completions (JSON / SSE) and embeddings live and inspect gateway response headers."
        actions={
          <div className="inline-flex rounded-lg border border-borderSubtle bg-surface p-1">
            {(["chat", "embeddings"] as PlaygroundMode[]).map((item) => (
              <button
                key={item}
                type="button"
                onClick={() => {
                  setMode(item);
                  setError(null);
                  setMeta(null);
                }}
                className={`rounded-md px-3.5 py-1.5 text-xs font-semibold transition-colors ${
                  mode === item ? "bg-brand text-white" : "text-slate-300 hover:text-white"
                }`}
              >
                {item === "chat" ? "Chat Completions" : "Embeddings"}
              </button>
            ))}
          </div>
        }
      />

      <Card>
        <form onSubmit={handleRun} className="space-y-4">
          <div className="grid gap-4 md:grid-cols-2">
            <Field label="Tenant API Key">
              <Input
                type="password"
                value={tenantApiKey}
                onChange={(e) => setTenantApiKey(e.target.value)}
                placeholder="lgk_live_..."
                className="font-mono text-xs"
              />
            </Field>

            {mode === "chat" ? (
              <div className="grid grid-cols-3 gap-2">
                <Field label="Model">
                  <Select
                    value={model}
                    onChange={(e) => setModel(e.target.value)}
                    className="px-2 text-xs"
                  >
                    {models.map((alias) => (
                      <option key={alias} value={alias}>
                        {alias}
                      </option>
                    ))}
                  </Select>
                </Field>
                <Field label="Routing">
                  <Select
                    value={routingStrategy}
                    onChange={(e) => setRoutingStrategy(e.target.value as "priority" | "cost")}
                    className="px-2 text-xs"
                  >
                    <option value="priority">priority</option>
                    <option value="cost">cost</option>
                  </Select>
                </Field>
                <Field label="Temp">
                  <Input
                    type="number"
                    min={0}
                    max={2}
                    step={0.1}
                    value={temperature}
                    onChange={(e) => setTemperature(Number(e.target.value))}
                    className="px-2 text-xs"
                  />
                </Field>
              </div>
            ) : (
              <Field label="Embedding Model">
                <Input
                  value={embedModel}
                  onChange={(e) => setEmbedModel(e.target.value)}
                  className="font-mono text-xs"
                />
              </Field>
            )}
          </div>

          {mode === "chat" ? (
            <>
              <Field label="User Prompt">
                <Textarea
                  rows={3}
                  value={prompt}
                  onChange={(e) => setPrompt(e.target.value)}
                />
              </Field>
              <div className="flex flex-wrap items-center justify-between gap-4">
                <div className="flex flex-wrap items-center gap-4 text-xs text-slate-300">
                  <label className="flex items-center gap-2">
                    <input
                      type="checkbox"
                      checked={stream}
                      onChange={(e) => setStream(e.target.checked)}
                    />
                    SSE Stream
                  </label>
                  <label className="flex items-center gap-2">
                    <input
                      type="checkbox"
                      checked={noCache}
                      onChange={(e) => setNoCache(e.target.checked)}
                    />
                    Cache-Control: no-cache
                  </label>
                  <Input
                    value={idempotencyKey}
                    onChange={(e) => setIdempotencyKey(e.target.value)}
                    placeholder="Idempotency-Key (optional)"
                    aria-label="Idempotency-Key"
                    className="w-56 py-1 font-mono text-xs"
                  />
                </div>
                <Button type="submit" disabled={running}>
                  <Play className="h-4 w-4" />
                  {running ? "Running..." : "Send Request"}
                </Button>
              </div>
            </>
          ) : (
            <>
              <Field label="Input Texts (one per line, 1–128 items)">
                <Textarea
                  rows={4}
                  value={embedInput}
                  onChange={(e) => setEmbedInput(e.target.value)}
                  className="font-mono text-xs"
                />
              </Field>
              <div className="flex justify-end">
                <Button type="submit" disabled={running}>
                  <Play className="h-4 w-4" />
                  {running ? "Embedding..." : "Generate Embeddings"}
                </Button>
              </div>
            </>
          )}
        </form>
      </Card>

      {error && <ErrorBanner message={error} />}

      {meta && (
        <Card className="space-y-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-2 text-xs">
              <Badge tone={meta.status < 400 ? "success" : "danger"}>HTTP {meta.status}</Badge>
              <Badge tone="neutral">{meta.latencyMs} ms</Badge>
              {meta.cache && (
                <Badge tone={statusToBadgeTone(meta.cache)}>X-Cache: {meta.cache}</Badge>
              )}
              {meta.similarity && <Badge tone="info">sim: {meta.similarity}</Badge>}
              {meta.provider && <Badge tone="neutral">provider: {meta.provider}</Badge>}
              {meta.failovers != null && <Badge tone="neutral">failovers: {meta.failovers}</Badge>}
              {meta.routingStrategy && <Badge tone="info">route: {meta.routingStrategy}</Badge>}
              {meta.idempotencyReplayed && (
                <Badge tone={meta.idempotencyReplayed === "true" ? "warning" : "neutral"}>
                  idempotent replay: {meta.idempotencyReplayed}
                </Badge>
              )}
              {meta.remainingRequests != null && (
                <Badge tone="neutral">rpm left: {meta.remainingRequests}</Badge>
              )}
              {meta.remainingTokens != null && (
                <Badge tone="neutral">tpm left: {meta.remainingTokens}</Badge>
              )}
            </div>
            {mode === "chat" && rawOutput && (
              <Button variant="ghost" size="sm" onClick={() => setShowRaw((prev) => !prev)}>
                {showRaw ? "Parsed View" : "Raw Payload"}
              </Button>
            )}
          </div>

          {(meta.requestId || meta.traceId) && (
            <p className="font-mono text-[11px] text-slate-400">
              X-Request-Id: {meta.requestId ?? "—"} &nbsp;|&nbsp; X-Trace-Id: {meta.traceId ?? "—"}
            </p>
          )}

          {mode === "chat" ? (
            <pre className="max-h-80 overflow-auto whitespace-pre-wrap rounded-lg border border-borderSubtle bg-canvas p-4 font-mono text-xs text-slate-100">
              {(showRaw ? rawOutput : output) || "(no body)"}
            </pre>
          ) : (
            embedResult && (
              <div className="space-y-3">
                <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-slate-300">
                  <span>
                    {embedResult.data.length} vector(s) •{" "}
                    {embedResult.data[0]?.embedding.length ?? 0} dimensions •{" "}
                    {embedResult.usage.total_tokens ?? 0} token(s)
                  </span>
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() => {
                      void navigator.clipboard.writeText(JSON.stringify(embedResult));
                      notify("Copied full embeddings JSON", "success");
                    }}
                  >
                    <Copy className="h-3.5 w-3.5" />
                    Copy JSON
                  </Button>
                </div>
                <div className="space-y-2">
                  {embedResult.data.map((item) => (
                    <div
                      key={item.index}
                      className="rounded-lg border border-borderSubtle bg-canvas p-3 font-mono text-[11px] text-slate-200"
                    >
                      <span className="text-brand">[{item.index}]</span> [
                      {item.embedding
                        .slice(0, 10)
                        .map((n) => n.toFixed(4))
                        .join(", ")}
                      {item.embedding.length > 10 ? ", …" : ""}]
                    </div>
                  ))}
                </div>
              </div>
            )
          )}
        </Card>
      )}
    </div>
  );
}
