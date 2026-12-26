package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.incident.DigestJob;
import com.gateway.llm_gateway.incident.IncidentAnalyzerService;
import com.gateway.llm_gateway.incident.IncidentDtos.AskRequest;
import com.gateway.llm_gateway.incident.IncidentDtos.AskResponse;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysis;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysisException;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalyzeRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;

/**
 * Admin endpoints for the read-only RAG Incident Analyzer (/admin/incidents/**).
 * Protected by AdminTokenAuthenticationFilter (ROLE_ADMIN).
 */
@RestController
@RequestMapping("/admin/incidents")
@RequiredArgsConstructor
public class AdminIncidentController {

    private final IncidentAnalyzerService analyzerService;
    private final DigestJob digestJob;

    @PostMapping("/analyze")
    public ResponseEntity<?> analyze(@Valid @RequestBody IncidentAnalyzeRequest request) {
        try {
            IncidentAnalysis analysis = analyzerService.analyze(request);
            return ResponseEntity.ok(analysis);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(errorBody("invalid_request", e.getMessage()));
        } catch (IncidentAnalysisException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(errorBody("analyzer_unavailable", e.getMessage()));
        }
    }

    @PostMapping("/ask")
    public ResponseEntity<?> ask(@Valid @RequestBody AskRequest request) {
        try {
            AskResponse response = analyzerService.ask(request);
            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(errorBody("invalid_request", e.getMessage()));
        } catch (IncidentAnalysisException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(errorBody("analyzer_unavailable", e.getMessage()));
        }
    }

    @PostMapping("/digests/run")
    public ResponseEntity<Map<String, Object>> runDigest(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        Instant windowTo = to != null ? to : Instant.now();
        Instant windowFrom = from != null ? from : windowTo.minus(15, ChronoUnit.MINUTES);
        Optional<String> ref = digestJob.generateDigest(windowFrom, windowTo);
        return ResponseEntity.ok(Map.of(
                "created", ref.isPresent(),
                "referenceId", ref.orElse("none"),
                "windowFrom", windowFrom,
                "windowTo", windowTo
        ));
    }

    private Map<String, Object> errorBody(String type, String message) {
        return Map.of("error", Map.of("type", type, "message", message));
    }
}
