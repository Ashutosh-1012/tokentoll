import http from "k6/http";
import { check } from "k6";

// Measures pure gateway overhead (mock-only model, excluding external LLM latency).
// Target (plan.md Phase 8): p95 < 10ms, error rate < 1%.
// Run: k6 run loadtest/gateway-overhead.js
const BASE_URL = __ENV.BASE_URL || "http://localhost:8080";
const API_KEY = __ENV.API_KEY || "lgk_live_demo1234567890abcdef1234567890";

export const options = {
  scenarios: {
    cached_overhead: {
      executor: "constant-arrival-rate",
      rate: 50,
      timeUnit: "1s",
      duration: "30s",
      preAllocatedVUs: 20,
      maxVUs: 100,
    },
  },
  thresholds: {
    http_req_duration: ["p(95)<10"],
    http_req_failed: ["rate<0.01"],
  },
};

export default function () {
  const res = http.post(
    `${BASE_URL}/v1/chat/completions`,
    JSON.stringify({
      model: "mock-only",
      temperature: 0.0,
      max_tokens: 32,
      messages: [{ role: "user", content: "Ping overhead benchmark" }],
    }),
    {
      headers: {
        Authorization: `Bearer ${API_KEY}`,
        "Content-Type": "application/json",
      },
    }
  );
  check(res, {
    "status 200": (r) => r.status === 200,
    "has request id": (r) => Boolean(r.headers["X-Request-Id"]),
    "has trace id": (r) => Boolean(r.headers["X-Trace-Id"]),
  });
}
