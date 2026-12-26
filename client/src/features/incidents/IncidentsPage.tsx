import { useMutation } from "@tanstack/react-query";
import { FileSearch, MessageSquare, Sparkles } from "lucide-react";
import { useState } from "react";
import { gatewayApi } from "@/lib/api";
import { extractErrorMessage, formatDateTime } from "@/lib/format";
import {
  Badge,
  Button,
  Card,
  ErrorBanner,
  Input,
  PageHeader,
  Select,
  statusToBadgeTone,
  useToast,
} from "@/components/ui";
import type { AskResponse, IncidentAnalysis } from "@/types/api";

export function IncidentsPage() {
  const { notify } = useToast();
  const [windowHours, setWindowHours] = useState(1);
  const [analysis, setAnalysis] = useState<IncidentAnalysis | null>(null);
  const [question, setQuestion] = useState("Why are errors, latency, or cache misses elevated?");
  const [askResponse, setAskResponse] = useState<AskResponse | null>(null);

  const runDigest = useMutation({
    mutationFn: gatewayApi.incidents.runDigest,
    onSuccess: (res) =>
      notify(
        res.created ? `Created digest ${res.referenceId}` : "No request logs found in window",
        res.created ? "success" : "info"
      ),
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  const analyze = useMutation({
    mutationFn: () => gatewayApi.incidents.analyze(windowHours),
    onSuccess: setAnalysis,
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  const ask = useMutation({
    mutationFn: () => gatewayApi.incidents.ask(question.trim()),
    onSuccess: setAskResponse,
    onError: (err) => notify(extractErrorMessage(err), "error"),
  });

  return (
    <div className="space-y-6">
      <PageHeader
        title="Incident Analyzer"
        description="Read-only RAG root-cause analyzer backed by pgvector log digests, operational runbooks, and strict citation validation."
      />

      <Card className="space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2">
            <FileSearch className="h-4 w-4 text-brand" />
            <h2 className="text-base font-semibold text-white">Window Analysis</h2>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <Select
              value={windowHours}
              onChange={(e) => setWindowHours(Number(e.target.value))}
              aria-label="Analysis window"
              className="w-auto py-1.5 text-xs"
            >
              <option value={1}>Last 1 hour</option>
              <option value={6}>Last 6 hours</option>
              <option value={24}>Last 24 hours</option>
            </Select>
            <Button
              variant="secondary"
              size="sm"
              disabled={runDigest.isPending}
              onClick={() => runDigest.mutate()}
            >
              {runDigest.isPending ? "Generating..." : "Generate Digest"}
            </Button>
            <Button size="sm" disabled={analyze.isPending} onClick={() => analyze.mutate()}>
              <Sparkles className="h-3.5 w-3.5" />
              {analyze.isPending ? "Analyzing..." : "Analyze Window"}
            </Button>
          </div>
        </div>

        {(analyze.error || runDigest.error) && (
          <ErrorBanner message={extractErrorMessage(analyze.error ?? runDigest.error)} />
        )}

        {analysis && (
          <div className="space-y-4 rounded-xl border border-borderSubtle bg-surfaceAlt/60 p-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <span className="text-xs uppercase text-slate-400">Confidence:</span>
                <Badge tone={statusToBadgeTone(analysis.confidence)}>{analysis.confidence}</Badge>
              </div>
              <span className="text-xs text-slate-400">
                Generated {formatDateTime(analysis.generatedAt)}
              </span>
            </div>

            <Section label="Summary">
              <p className="text-sm text-slate-100">{analysis.summary}</p>
            </Section>

            <Section label="Probable Cause">
              <p className="text-sm font-medium text-white">{analysis.probableCause}</p>
            </Section>

            <Section label="Validated Evidence Citations">
              <div className="space-y-2">
                {analysis.evidence.map((c, i) => (
                  <div
                    key={i}
                    className="rounded-lg border border-borderSubtle bg-surface px-3 py-2 text-xs"
                  >
                    <Badge tone="info" className="mr-2">
                      {c.type}
                    </Badge>
                    <span className="font-mono text-white">{c.reference}</span>
                    {c.excerpt && <p className="mt-1 text-slate-400">{c.excerpt}</p>}
                  </div>
                ))}
              </div>
            </Section>

            <Section label="Recommended Actions (Read-Only)">
              <ul className="list-disc space-y-1 pl-5 text-sm text-slate-200">
                {analysis.recommendedActions.map((action, i) => (
                  <li key={i}>{action}</li>
                ))}
              </ul>
            </Section>
          </div>
        )}
      </Card>

      <Card className="space-y-4">
        <div className="flex items-center gap-2">
          <MessageSquare className="h-4 w-4 text-brand" />
          <h2 className="text-base font-semibold text-white">Ask About Gateway Behavior</h2>
        </div>

        <form
          onSubmit={(e) => {
            e.preventDefault();
            if (question.trim()) ask.mutate();
          }}
          className="flex flex-wrap gap-2"
        >
          <Input
            value={question}
            onChange={(e) => setQuestion(e.target.value)}
            maxLength={1000}
            className="min-w-[260px] flex-1"
          />
          <Button type="submit" disabled={!question.trim() || ask.isPending}>
            {ask.isPending ? "Searching..." : "Ask"}
          </Button>
        </form>

        {ask.error && <ErrorBanner message={extractErrorMessage(ask.error)} />}

        {askResponse && (
          <div className="space-y-3 rounded-lg border border-borderSubtle bg-surfaceAlt/60 p-4">
            <p className="text-sm text-slate-100">{askResponse.answer}</p>
            <div className="space-y-1.5">
              {askResponse.citations.map((c, i) => (
                <div key={i} className="text-xs text-slate-300">
                  <Badge tone="info" className="mr-2">
                    {c.type}
                  </Badge>
                  <span className="font-mono text-white">{c.reference}</span>
                </div>
              ))}
            </div>
          </div>
        )}
      </Card>
    </div>
  );
}

function Section({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div>
      <p className="mb-1 text-xs font-semibold uppercase text-slate-400">{label}</p>
      {children}
    </div>
  );
}
