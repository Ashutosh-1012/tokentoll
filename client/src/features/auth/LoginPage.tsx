import { Lock, ShieldCheck } from "lucide-react";
import { useState, type FormEvent } from "react";
import { useLocation, useNavigate } from "react-router-dom";
import { extractErrorMessage } from "@/lib/format";
import { Button, Card, ErrorBanner, Input } from "@/components/ui";
import { useAuth } from "./AuthContext";

export function LoginPage() {
  const { login } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const from = (location.state as { from?: string } | null)?.from ?? "/overview";

  const [tokenInput, setTokenInput] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setSubmitting(true);
    try {
      await login(tokenInput);
      navigate(from, { replace: true });
    } catch (err) {
      setError(extractErrorMessage(err));
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="flex min-h-screen items-center justify-center bg-canvas p-4">
      <Card className="w-full max-w-md space-y-5 p-7">
        <div className="flex items-center gap-3">
          <div className="rounded-xl bg-brand-soft p-3 text-brand">
            <ShieldCheck className="h-6 w-6" />
          </div>
          <div>
            <h1 className="text-xl font-bold text-white">LLM Gateway</h1>
            <p className="text-xs text-slate-400">Sign in to the operator control plane</p>
          </div>
        </div>

        {error && <ErrorBanner message={error} />}

        <form onSubmit={handleSubmit} className="space-y-4">
          <div>
            <label htmlFor="admin-token" className="mb-1.5 block text-xs font-medium text-slate-300">
              Admin Bearer Token
            </label>
            <div className="relative">
              <Lock className="pointer-events-none absolute left-3 top-2.5 h-4 w-4 text-slate-400" />
              <Input
                id="admin-token"
                type="password"
                autoComplete="current-password"
                required
                value={tokenInput}
                onChange={(e) => setTokenInput(e.target.value)}
                placeholder="Enter ADMIN_TOKEN"
                className="pl-9"
              />
            </div>
            <p className="mt-1.5 text-[11px] text-slate-400">
              Verified live against <code className="font-mono">/admin/health/providers</code> and
              stored only in <code className="font-mono">sessionStorage</code>.
            </p>
          </div>

          <Button type="submit" className="w-full" disabled={submitting || !tokenInput.trim()}>
            {submitting ? "Verifying token..." : "Sign in"}
          </Button>
        </form>
      </Card>
    </div>
  );
}
