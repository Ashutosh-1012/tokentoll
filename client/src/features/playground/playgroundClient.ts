import { ENV } from "@/lib/env";
import type { EmbeddingsResponse } from "@/types/api";

export interface PlaygroundMeta {
  status: number;
  latencyMs: number;
  cache?: string | null;
  similarity?: string | null;
  provider?: string | null;
  failovers?: string | null;
  routingStrategy?: string | null;
  idempotencyReplayed?: string | null;
  remainingRequests?: string | null;
  remainingTokens?: string | null;
  requestId?: string | null;
  traceId?: string | null;
}

export interface ChatRequestParams {
  apiKey: string;
  model: string;
  routingStrategy: "priority" | "cost";
  temperature: number;
  stream: boolean;
  noCache: boolean;
  idempotencyKey?: string;
  prompt: string;
  onChunk: (parsedText: string, rawSse: string) => void;
}

function extractMeta(res: Response, startMs: number): PlaygroundMeta {
  return {
    status: res.status,
    latencyMs: Math.round(performance.now() - startMs),
    cache: res.headers.get("X-Cache"),
    similarity: res.headers.get("X-Cache-Similarity"),
    provider: res.headers.get("X-Gateway-Provider"),
    failovers: res.headers.get("X-Gateway-Failovers"),
    routingStrategy: res.headers.get("X-Gateway-Routing-Strategy"),
    idempotencyReplayed: res.headers.get("X-Idempotency-Replayed"),
    remainingRequests: res.headers.get("X-RateLimit-Remaining-Requests"),
    remainingTokens: res.headers.get("X-RateLimit-Remaining-Tokens"),
    requestId: res.headers.get("X-Request-Id"),
    traceId: res.headers.get("X-Trace-Id"),
  };
}

async function readGatewayError(res: Response): Promise<string> {
  const raw = await res.text();
  try {
    const parsed = JSON.parse(raw) as {
      error?: { type?: string; message?: string; request_id?: string };
    };
    if (parsed.error?.message) {
      const tag = parsed.error.type ? `[${parsed.error.type}] ` : "";
      const id = parsed.error.request_id ? ` (${parsed.error.request_id})` : "";
      return `HTTP ${res.status}: ${tag}${parsed.error.message}${id}`;
    }
  } catch {
    // Non-JSON response body
  }
  return `HTTP ${res.status}: ${raw || res.statusText}`;
}

export function extractSseText(rawSse: string): string {
  const chunks: string[] = [];
  for (const line of rawSse.split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed.startsWith("data:")) continue;
    const payload = trimmed.slice(5).trim();
    if (!payload || payload === "[DONE]") continue;
    try {
      const json = JSON.parse(payload) as {
        choices?: { delta?: { content?: string }; message?: { content?: string } }[];
        error?: { message?: string };
      };
      if (json.error?.message) {
        chunks.push(`\n[stream error: ${json.error.message}]`);
        continue;
      }
      const piece = json.choices?.[0]?.delta?.content ?? json.choices?.[0]?.message?.content;
      if (piece) chunks.push(piece);
    } catch {
      // Ignore incomplete trailing SSE fragment while chunk is still arriving
    }
  }
  return chunks.join("");
}

export async function runChatRequest(
  params: ChatRequestParams
): Promise<{ meta: PlaygroundMeta; text?: string; raw?: string; error?: string }> {
  const start = performance.now();
  const headers: Record<string, string> = {
    Authorization: `Bearer ${params.apiKey.trim()}`,
    "Content-Type": "application/json",
    "X-Gateway-Routing-Strategy": params.routingStrategy,
    Accept: params.stream ? "text/event-stream" : "application/json",
  };
  if (params.noCache) headers["Cache-Control"] = "no-cache";
  if (params.idempotencyKey?.trim()) headers["Idempotency-Key"] = params.idempotencyKey.trim();

  const res = await fetch(`${ENV.API_BASE_URL}/v1/chat/completions`, {
    method: "POST",
    headers,
    body: JSON.stringify({
      model: params.model,
      temperature: params.temperature,
      stream: params.stream,
      messages: [{ role: "user", content: params.prompt }],
    }),
  });

  const meta = extractMeta(res, start);
  if (!res.ok) {
    return { meta, error: await readGatewayError(res) };
  }

  if (params.stream && res.body) {
    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let raw = "";
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      raw += decoder.decode(value, { stream: true });
      params.onChunk(extractSseText(raw), raw);
    }
    return {
      meta: { ...meta, latencyMs: Math.round(performance.now() - start) },
      text: extractSseText(raw),
      raw,
    };
  }

  const json = (await res.json()) as { choices?: { message?: { content?: string } }[] };
  const content = json.choices?.[0]?.message?.content ?? JSON.stringify(json, null, 2);
  return { meta, text: content, raw: JSON.stringify(json, null, 2) };
}

export async function runEmbeddingsRequest(
  apiKey: string,
  model: string,
  inputText: string
): Promise<{ meta: PlaygroundMeta; result?: EmbeddingsResponse; error?: string }> {
  const start = performance.now();
  const lines = inputText
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean);

  const res = await fetch(`${ENV.API_BASE_URL}/v1/embeddings`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${apiKey.trim()}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      model,
      input: lines.length === 1 ? lines[0] : lines,
    }),
  });

  const meta = extractMeta(res, start);
  if (!res.ok) {
    return { meta, error: await readGatewayError(res) };
  }
  return { meta, result: (await res.json()) as EmbeddingsResponse };
}
