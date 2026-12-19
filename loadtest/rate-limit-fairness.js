/**
 * Phase 4 k6 Multi-Tenant Fairness Test
 *
 * Proves that one noisy tenant flooding the gateway at ~10x its RPM limit receives
 * HTTP 429 (with Retry-After and X-RateLimit-* headers) while two well-behaved
 * tenants experience 0% errors and stable response latency.
 *
 * Usage (gateway running on http://localhost:8080 with Postgres + Redis up):
 *   k6 run loadtest/rate-limit-fairness.js
 *
 * Optional env overrides:
 *   BASE_URL=http://localhost:8080
 *   ADMIN_TOKEN=lgk_admin_dev_token
 *   TENANT_A_KEY=... TENANT_B_KEY=... TENANT_C_KEY=... (skips auto-provisioning)
 */
import http from 'k6/http';
import { check } from 'k6';
import { Rate, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const ADMIN_TOKEN = __ENV.ADMIN_TOKEN || 'lgk_admin_dev_token';

const tenantAFailures = new Rate('tenant_a_failures');
const tenantBFailures = new Rate('tenant_b_failures');
const noisy429Rate = new Rate('noisy_tenant_429_rate');
const noisyUnexpectedErrors = new Rate('noisy_tenant_unexpected_errors');
const tenantALatency = new Trend('tenant_a_duration_ms', true);
const tenantBLatency = new Trend('tenant_b_duration_ms', true);

export const options = {
  scenarios: {
    // Tenant A: well within 120 RPM (~2 req/s -> 0.5 req/s here)
    well_behaved_a: {
      executor: 'constant-arrival-rate',
      rate: 30,
      timeUnit: '1m',
      duration: '30s',
      preAllocatedVUs: 3,
      maxVUs: 10,
      exec: 'runTenantA',
    },
    // Tenant B: well within 120 RPM (~2 req/s -> 0.5 req/s here)
    well_behaved_b: {
      executor: 'constant-arrival-rate',
      rate: 30,
      timeUnit: '1m',
      duration: '30s',
      preAllocatedVUs: 3,
      maxVUs: 10,
      exec: 'runTenantB',
    },
    // Tenant C: limit 12 RPM (0.2 req/s), flooding at 120 RPM (10x limit!)
    noisy_tenant_c: {
      executor: 'constant-arrival-rate',
      rate: 120,
      timeUnit: '1m',
      duration: '30s',
      preAllocatedVUs: 10,
      maxVUs: 25,
      exec: 'runNoisyTenantC',
    },
  },
  thresholds: {
    tenant_a_failures: ['rate==0'],
    tenant_b_failures: ['rate==0'],
    noisy_tenant_unexpected_errors: ['rate==0'],
    noisy_tenant_429_rate: ['rate>0.5'],
    tenant_a_duration_ms: ['p(95)<500'],
    tenant_b_duration_ms: ['p(95)<500'],
  },
};

function createTenantAndKey(name, rpmLimit, tpmLimit) {
  const adminHeaders = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${ADMIN_TOKEN}`,
  };

  const tResp = http.post(
    `${BASE_URL}/admin/tenants`,
    JSON.stringify({
      name,
      plan: 'standard',
      rpmLimit,
      tpmLimit,
      monthlyTokenBudget: 1000000,
    }),
    { headers: adminHeaders }
  );

  if (tResp.status !== 201) {
    throw new Error(`Failed creating tenant ${name}: ${tResp.status} ${tResp.body}`);
  }
  const tenantId = tResp.json('id');

  const kResp = http.post(
    `${BASE_URL}/admin/tenants/${tenantId}/keys`,
    JSON.stringify({ label: 'k6-fairness' }),
    { headers: adminHeaders }
  );

  if (kResp.status !== 201) {
    throw new Error(`Failed creating key for ${name}: ${kResp.status} ${kResp.body}`);
  }
  return kResp.json('key');
}

export function setup() {
  if (__ENV.TENANT_A_KEY && __ENV.TENANT_B_KEY && __ENV.TENANT_C_KEY) {
    return {
      keyA: __ENV.TENANT_A_KEY,
      keyB: __ENV.TENANT_B_KEY,
      keyC: __ENV.TENANT_C_KEY,
    };
  }

  const suffix = Date.now();
  return {
    keyA: createTenantAndKey(`k6-fair-a-${suffix}`, 120, 100000),
    keyB: createTenantAndKey(`k6-fair-b-${suffix}`, 120, 100000),
    keyC: createTenantAndKey(`k6-noisy-c-${suffix}`, 12, 100000),
  };
}

function sendCompletion(apiKey, promptText) {
  return http.post(
    `${BASE_URL}/v1/chat/completions`,
    JSON.stringify({
      model: 'mock-only',
      max_tokens: 32,
      messages: [{ role: 'user', content: promptText }],
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${apiKey}`,
      },
    }
  );
}

export function runTenantA(data) {
  const res = sendCompletion(data.keyA, 'Fairness test tenant A');
  tenantALatency.add(res.timings.duration);
  const ok = check(res, {
    'tenant A status 200': (r) => r.status === 200,
    'tenant A has rate limit headers': (r) =>
      r.headers['X-Ratelimit-Limit-Requests'] !== undefined &&
      r.headers['X-Ratelimit-Remaining-Requests'] !== undefined,
  });
  tenantAFailures.add(!ok);
}

export function runTenantB(data) {
  const res = sendCompletion(data.keyB, 'Fairness test tenant B');
  tenantBLatency.add(res.timings.duration);
  const ok = check(res, {
    'tenant B status 200': (r) => r.status === 200,
    'tenant B has rate limit headers': (r) =>
      r.headers['X-Ratelimit-Limit-Requests'] !== undefined &&
      r.headers['X-Ratelimit-Remaining-Requests'] !== undefined,
  });
  tenantBFailures.add(!ok);
}

export function runNoisyTenantC(data) {
  const res = sendCompletion(data.keyC, 'Noisy flood tenant C');
  if (res.status === 429) {
    noisy429Rate.add(true);
    const valid429 = check(res, {
      '429 includes Retry-After': (r) => Number(r.headers['Retry-After']) >= 1,
      '429 includes error.type rate_limit_exceeded': (r) =>
        r.json('error.type') === 'rate_limit_exceeded',
      '429 includes X-Request-Id': (r) => r.headers['X-Request-Id'] !== undefined,
    });
    noisyUnexpectedErrors.add(!valid429);
  } else if (res.status === 200) {
    noisy429Rate.add(false);
    noisyUnexpectedErrors.add(false);
  } else {
    noisy429Rate.add(false);
    noisyUnexpectedErrors.add(true);
  }
}
