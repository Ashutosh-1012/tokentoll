package com.gateway.llm_gateway.incident;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.cache.EmbeddingClient;
import com.gateway.llm_gateway.config.GatewayProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Ingests operational runbooks (docs/runbooks/*.md) into incident_docs as chunked,
 * PII-redacted, embedded documents on startup (or when invoked explicitly in tests).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RunbookIngestionService implements ApplicationRunner {

    private static final ObjectMapper METADATA_MAPPER = new ObjectMapper();

    private final JdbcTemplate jdbcTemplate;
    private final EmbeddingClient embeddingClient;
    private final SensitiveDataRedactor redactor;
    private final GatewayProperties gatewayProperties;

    @Override
    public void run(ApplicationArguments args) {
        if (!gatewayProperties.getIncidents().isEnabled()
                || !gatewayProperties.getIncidents().isIngestRunbooksOnStartup()) {
            return;
        }
        try {
            Path configured = Path.of(gatewayProperties.getIncidents().getRunbooksDir());
            Path resolved = resolveRunbooksDir(configured);
            int count = ingestFromDirectory(resolved);
            log.info("Ingested {} runbook chunks into incident_docs from {}", count, resolved);
        } catch (Exception e) {
            log.warn("Runbook ingestion skipped/failed on startup: {}", e.getMessage());
        }
    }

    private Path resolveRunbooksDir(Path configured) {
        if (Files.isDirectory(configured)) {
            return configured;
        }
        if (!configured.isAbsolute()) {
            Path parentFallback = Path.of("..").resolve(configured);
            if (Files.isDirectory(parentFallback)) {
                return parentFallback;
            }
        }
        return configured;
    }

    public int ingestFromDirectory(Path directory) throws IOException {
        if (directory == null || !Files.isDirectory(directory)) {
            log.warn("Runbooks directory does not exist: {}", directory);
            return 0;
        }

        List<Path> markdownFiles;
        try (Stream<Path> stream = Files.list(directory)) {
            markdownFiles = stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".md"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        }

        int ingested = 0;
        for (Path file : markdownFiles) {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            String normalizedPath = "docs/runbooks/" + file.getFileName().toString();
            String docTitle = extractTitle(raw, file.getFileName().toString());
            List<Chunk> chunks = splitByHeading(raw, docTitle);

            for (int i = 0; i < chunks.size(); i++) {
                Chunk chunk = chunks.get(i);
                String redacted = redactor.redact(chunk.content());
                String referenceId = normalizedPath + "#chunk-" + i;
                float[] embedding = embeddingClient.embed(chunk.title() + "\n" + redacted)
                        .orElseGet(() -> embeddingClient.embedLocal(chunk.title() + "\n" + redacted));
                String vectorLiteral = EmbeddingClient.toPgVectorLiteral(embedding);

                String metadataJson = METADATA_MAPPER.writeValueAsString(Map.of(
                        "file", file.getFileName().toString(),
                        "chunk", i
                ));
                jdbcTemplate.update("""
                        INSERT INTO incident_docs (source, reference_id, title, content, metadata, embedding)
                        VALUES ('runbook', ?, ?, ?, CAST(? AS jsonb), CAST(? AS vector))
                        ON CONFLICT (source, reference_id)
                        DO UPDATE SET title = EXCLUDED.title,
                                      content = EXCLUDED.content,
                                      metadata = EXCLUDED.metadata,
                                      embedding = EXCLUDED.embedding
                        """,
                        referenceId,
                        chunk.title(),
                        redacted,
                        metadataJson,
                        vectorLiteral
                );
                ingested++;
            }
        }
        return ingested;
    }

    private String extractTitle(String markdown, String fallback) {
        for (String line : markdown.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("# ")) {
                return trimmed.substring(2).trim();
            }
        }
        return fallback;
    }

    List<Chunk> splitByHeading(String markdown, String docTitle) {
        List<Chunk> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        String sectionTitle = docTitle;

        for (String line : markdown.split("\\R")) {
            if (line.trim().startsWith("## ")) {
                if (!current.isEmpty()) {
                    chunks.add(new Chunk(sectionTitle, current.toString().trim()));
                    current.setLength(0);
                }
                sectionTitle = docTitle + " — " + line.trim().substring(3).trim();
            }
            current.append(line).append('\n');
        }
        if (!current.isEmpty()) {
            chunks.add(new Chunk(sectionTitle, current.toString().trim()));
        }
        return chunks;
    }

    record Chunk(String title, String content) {}
}
