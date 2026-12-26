import http from "k6/http";
import { check } from "k6";

// Simulates a rate-limit storm (burst exceeding tenant RPM/TPM limits -> sustained 429s)
// followed by digest generation and incident analysis.
// Run: k6 run loadtest/sim-rate-limit-storm.js
const BASE_URL = __ENV.BASE_URL || "http://localhost:8080";
const API_KEY = __ENV.API_KEY || "lgk_live_demo1234567890abcdef1234567890";
const ADMIN_TOKEN = __ENV.ADMIN_TOKEN || "lgk_admin_dev_token";

export const options = {
  vus: 20,
  duration: "15s",
};

export function setup() {
  return { from: new Date().toISOString() };
}

export default function () {
  const res = http.post(
    `${BASE_URL}/v1/chat/completions`,
    JSON.stringify({
      model: "mock-only",
      temperature: 0,
      max_tokens: 2048,
      messages: [{ role: "user", content: "Burst traffic for rate-limit storm simulation" }],
    }),
    {
      headers: {
        Authorization: `Bearer ${API_KEY}`,
        "Content-Type": "application/json",
      },
    }
  );
  check(res, { "received 200 or 429": (r) => r.status === 200 || r.status === 429 });
}

export function teardown(data) {
  const to = new Date().toISOString();
  http.post(`${BASE_URL}/admin/incidents/digests/run`, null, {
    headers: { Authorization: `Bearer ${ADMIN_TOKEN}` },
  });
  const analysis = http.post(
    `${BASE_URL}/admin/incidents/analyze`,
    JSON.stringify({ from: data.from, to }),
    { headers: { Authorization: `Bearer ${ADMIN_TOKEN}`, "Content-Type": "application/json" } }
  );
  console.log(`Rate-limit storm analysis (${analysis.status}): ${analysis.body}`);
}
