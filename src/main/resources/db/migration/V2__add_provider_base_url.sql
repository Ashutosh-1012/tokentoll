-- Flyway Migration V2: Add base_url to providers and update seed data
--
-- WHY THIS MIGRATION?
-- The ProviderAdapter needs to know *where* to call each provider.
-- We store the URL in the database so it can be changed via config or admin API
-- without redeploying the application.
-- base_url examples:
--   openai  -> https://api.openai.com
--   ollama  -> http://localhost:11434
--   mock    -> (not used, internal)

ALTER TABLE providers
    ADD COLUMN IF NOT EXISTS base_url VARCHAR(255);

-- Update existing seeded providers with their base URLs
UPDATE providers SET base_url = 'https://api.openai.com' WHERE id = 'openai';
UPDATE providers SET base_url = 'http://localhost:11434'  WHERE id = 'ollama';
UPDATE providers SET base_url = 'internal'                WHERE id = 'mock';

-- Alter to NOT NULL after backfill
ALTER TABLE providers
    ALTER COLUMN base_url SET NOT NULL;
