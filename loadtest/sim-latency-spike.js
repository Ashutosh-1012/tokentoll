import http from "k6/http";
import { check, sleep } from "k6";

// Simulates a latency spike scenario by issuing uncached requests concurrently
// (pair with MockProviderService chaos latencyMs >= 2000ms or slow upstream).
// Run: k6 run loadtest/sim-latency-spike.js
const BASE_URL = __ENV.BASE_URL || "http://localhost:8080";
const API_KEY = __ENV.API_KEY || "lgk_live_demo1234567890abcdef1234567890";
const ADMIN_TOKEN = __ENV.ADMIN_TOKEN || "lgk_admin_dev_token";

export const options = {
  vus: 8,
  duration: "20s",
};

export function setup() {
  return { from: new Date().toISOString() };
}

export default function () {
  const res = http.post(
    `${BASE_URL}/v1/chat/completions`,
    JSON.stringify({
      model: "mock-only",
      temperature: 0.5,
      messages: [{ role: "user", content: `Latency spike probe ${__VU}-${__ITER}` }],
    }),
    {
      headers: {
        Authorization: `Bearer ${API_KEY}`,
        "Content-Type": "application/json",
        "Cache-Control": "no-cache",
      },
    }
  );
  check(res, { "completed or timeout": (r) => r.status === 200 || r.status === 503 || r.status === 504 });
  sleep(0.3);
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
  console.log(`Latency spike analysis (${analysis.status}): ${analysis.body}`);
}
