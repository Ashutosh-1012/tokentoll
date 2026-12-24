-- Flyway Migration V5: Incident Knowledge Base (Digests + Runbooks) with pgvector HNSW Index
-- Powers the read-only RAG Incident Analyzer (Phase 7 / M7).

CREATE TABLE IF NOT EXISTS incident_docs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    source VARCHAR(32) NOT NULL CHECK (source IN ('log_digest', 'runbook')),
    reference_id VARCHAR(255) NOT NULL,
    title VARCHAR(255),
    content TEXT NOT NULL,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    embedding vector(1536),
    window_start TIMESTAMP WITH TIME ZONE,
    window_end TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_incident_docs_source_ref
    ON incident_docs(source, reference_id);

CREATE INDEX IF NOT EXISTS idx_incident_docs_created_at
    ON incident_docs(created_at DESC);

CREATE INDEX IF NOT EXISTS idx_incident_docs_embedding_hnsw
    ON incident_docs USING hnsw (embedding vector_cosine_ops);
