package com.gateway.llm_gateway.controller;

import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Serves the canonical docs/openapi.yaml specification for Swagger UI in non-production profiles.
 */
@RestController
@Profile("!prod")
public class OpenApiSpecController {

    @GetMapping(value = "/openapi.yaml", produces = "application/yaml")
    public ResponseEntity<String> getOpenApiSpec() throws IOException {
        Path direct = Path.of("docs/openapi.yaml");
        Path resolved = Files.exists(direct) ? direct : Path.of("..", "docs/openapi.yaml");
        if (!Files.exists(resolved)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/yaml"))
                .body(Files.readString(resolved, StandardCharsets.UTF_8));
    }
}
