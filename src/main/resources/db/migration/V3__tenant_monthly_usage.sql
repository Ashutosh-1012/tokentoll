-- Flyway Migration V3: Tenant Monthly Token Usage Tracking
-- Persists monthly token totals flushed periodically from Redis (budget:{tenantId}:{yyyyMM}).
-- Keyed by (tenant_id, year_month) in UTC so monthly rollovers occur naturally without reset jobs.

CREATE TABLE IF NOT EXISTS tenant_monthly_usage (
    tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    year_month VARCHAR(6) NOT NULL,
    tokens_used BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    PRIMARY KEY (tenant_id, year_month)
);

CREATE INDEX IF NOT EXISTS idx_tenant_monthly_usage_ym
    ON tenant_monthly_usage(year_month);
