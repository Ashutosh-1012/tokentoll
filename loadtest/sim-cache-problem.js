import http from "k6/http";
import { check, sleep } from "k6";

// Simulates a semantic cache problem (0% hit rate via Cache-Control: no-cache + unique prompts)
// and verifies the incident analyzer identifies cache degradation.
// Run: k6 run loadtest/sim-cache-problem.js
const BASE_URL = __ENV.BASE_URL || "http://localhost:8080";
const API_KEY = __ENV.API_KEY || "lgk_live_demo1234567890abcdef1234567890";
const ADMIN_TOKEN = __ENV.ADMIN_TOKEN || "lgk_admin_dev_token";

export const options = {
  vus: 3,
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
      temperature: 0.9,
      messages: [{ role: "user", content: `Unique uncached prompt ${__VU}-${__ITER}-${Date.now()}` }],
    }),
    {
      headers: {
        Authorization: `Bearer ${API_KEY}`,
        "Content-Type": "application/json",
        "Cache-Control": "no-cache",
      },
    }
  );
  check(res, {
    "status 200": (r) => r.status === 200,
    "cache bypassed": (r) => r.headers["X-Cache"] === "BYPASS",
  });
  sleep(0.2);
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
  console.log(`Cache problem analysis (${analysis.status}): ${analysis.body}`);
}
