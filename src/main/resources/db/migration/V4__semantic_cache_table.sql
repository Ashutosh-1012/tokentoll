-- Flyway Migration V4: Semantic Cache Table with pgvector HNSW Index
-- Stores per-tenant, per-model cached chat completion responses for exact SHA-256
-- and cosine-similarity semantic lookup.

CREATE TABLE IF NOT EXISTS semantic_cache (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    model VARCHAR(100) NOT NULL,
    prompt_hash VARCHAR(64) NOT NULL,
    prompt_embedding vector(1536),
    response JSONB NOT NULL,
    hit_count INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    expires_at TIMESTAMP WITH TIME ZONE
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_semantic_cache_tenant_model_hash
    ON semantic_cache(tenant_id, model, prompt_hash);

CREATE INDEX IF NOT EXISTS idx_semantic_cache_expires_at
    ON semantic_cache(expires_at);

CREATE INDEX IF NOT EXISTS idx_semantic_cache_embedding_hnsw
    ON semantic_cache USING hnsw (prompt_embedding vector_cosine_ops);
