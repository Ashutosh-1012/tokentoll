-- Flyway Migration V1: Core Schema & Seed Data
-- Enables pgvector extension for subsequent semantic caching
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- 1. Tenants Table
CREATE TABLE tenants (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name VARCHAR(100) NOT NULL UNIQUE,
    plan VARCHAR(50) NOT NULL DEFAULT 'standard',
    rpm_limit INT NOT NULL DEFAULT 60,
    tpm_limit INT NOT NULL DEFAULT 40000,
    monthly_token_budget BIGINT NOT NULL DEFAULT 1000000,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW()
);

-- 2. API Keys Table
CREATE TABLE api_keys (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    key_hash VARCHAR(64) NOT NULL UNIQUE,
    key_prefix VARCHAR(16) NOT NULL,
    label VARCHAR(100) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_api_keys_hash ON api_keys(key_hash);
CREATE INDEX idx_api_keys_tenant ON api_keys(tenant_id);

-- 3. Providers Table
CREATE TABLE providers (
    id VARCHAR(50) PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    priority INT NOT NULL DEFAULT 1,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    cost_per_1k_input NUMERIC(10, 6) DEFAULT 0.0,
    cost_per_1k_output NUMERIC(10, 6) DEFAULT 0.0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW()
);

-- 4. Request Logs Table (Audit & Observability)
CREATE TABLE request_logs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    provider VARCHAR(50) NOT NULL,
    model VARCHAR(100) NOT NULL,
    status INT NOT NULL,
    cache_hit BOOLEAN NOT NULL DEFAULT FALSE,
    failover_count INT NOT NULL DEFAULT 0,
    input_tokens INT NOT NULL DEFAULT 0,
    output_tokens INT NOT NULL DEFAULT 0,
    latency_ms INT NOT NULL,
    error_type VARCHAR(100),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_request_logs_tenant_time ON request_logs(tenant_id, created_at DESC);
CREATE INDEX idx_request_logs_created_at ON request_logs(created_at DESC);

-- Seed Data: Initial Demo Tenant
INSERT INTO tenants (id, name, plan, rpm_limit, tpm_limit, monthly_token_budget)
VALUES (
    '00000000-0000-0000-0000-000000000001',
    'demo-tenant',
    'enterprise',
    120,
    100000,
    10000000
) ON CONFLICT (id) DO NOTHING;

-- Seed Data: Initial Providers
INSERT INTO providers (id, name, priority, enabled, cost_per_1k_input, cost_per_1k_output)
VALUES 
    ('mock', 'Mock Provider', 99, TRUE, 0.0, 0.0),
    ('openai', 'OpenAI', 1, TRUE, 0.0015, 0.002),
    ('ollama', 'Ollama Local', 2, TRUE, 0.0, 0.0)
ON CONFLICT (id) DO NOTHING;

-- Seed Data: Initial Demo API Key
-- Raw key: lgk_live_demo1234567890abcdef1234567890
-- Prefix: lgk_live_dem
-- SHA-256: 47c3491d42c02a31549f5f7af207b7f265792b967db02d76056b1bccbb313024
INSERT INTO api_keys (id, tenant_id, key_hash, key_prefix, label, active)
VALUES (
    '00000000-0000-0000-0000-000000000002',
    '00000000-0000-0000-0000-000000000001',
    '47c3491d42c02a31549f5f7af207b7f265792b967db02d76056b1bccbb313024',
    'lgk_live_dem',
    'Demo Default Key',
    TRUE
) ON CONFLICT (id) DO NOTHING;
