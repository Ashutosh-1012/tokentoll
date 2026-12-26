import http from "k6/http";
import { check, sleep } from "k6";

// Simulates a provider outage scenario (503 / circuit breaker OPEN / failover)
// by disabling the primary provider via Admin API (optional) or hammering an unavailable model,
// then triggering POST /admin/incidents/analyze.
// Run: k6 run loadtest/sim-provider-outage.js
const BASE_URL = __ENV.BASE_URL || "http://localhost:8080";
const API_KEY = __ENV.API_KEY || "lgk_live_demo1234567890abcdef1234567890";
const ADMIN_TOKEN = __ENV.ADMIN_TOKEN || "lgk_admin_dev_token";

export const options = {
  vus: 5,
  duration: "20s",
};

export function setup() {
  // Temporarily disable mock provider if running against mock-only to provoke 503 outage telemetry
  if (__ENV.DISABLE_MOCK === "true") {
    http.patch(
      `${BASE_URL}/admin/providers/mock`,
      JSON.stringify({ enabled: false }),
      { headers: { Authorization: `Bearer ${ADMIN_TOKEN}`, "Content-Type": "application/json" } }
    );
  }
  return { from: new Date().toISOString() };
}

export default function () {
  const res = http.post(
    `${BASE_URL}/v1/chat/completions`,
    JSON.stringify({
      model: "mock-only",
      temperature: 0,
      messages: [{ role: "user", content: "Health probe during simulated outage" }],
    }),
    {
      headers: {
        Authorization: `Bearer ${API_KEY}`,
        "Content-Type": "application/json",
      },
    }
  );
  check(res, { "received 200 or 503": (r) => r.status === 200 || r.status === 503 });
  sleep(0.2);
}

export function teardown(data) {
  if (__ENV.DISABLE_MOCK === "true") {
    http.patch(
      `${BASE_URL}/admin/providers/mock`,
      JSON.stringify({ enabled: true }),
      { headers: { Authorization: `Bearer ${ADMIN_TOKEN}`, "Content-Type": "application/json" } }
    );
  }
  const to = new Date().toISOString();
  http.post(`${BASE_URL}/admin/incidents/digests/run`, null, {
    headers: { Authorization: `Bearer ${ADMIN_TOKEN}` },
  });
  const analysis = http.post(
    `${BASE_URL}/admin/incidents/analyze`,
    JSON.stringify({ from: data.from, to }),
    { headers: { Authorization: `Bearer ${ADMIN_TOKEN}`, "Content-Type": "application/json" } }
  );
  console.log(`Provider outage analysis (${analysis.status}): ${analysis.body}`);
}
