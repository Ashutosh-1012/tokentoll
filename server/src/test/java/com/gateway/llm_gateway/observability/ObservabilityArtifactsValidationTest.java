package com.gateway.llm_gateway.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.testutil.RepoPaths;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ObservabilityArtifactsValidationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void dashboardsAreValidJsonWithNonEmptyPanels() throws Exception {
        List<String> dashboards = List.of(
                "deploy/grafana/dashboards/01-gateway-overview.json",
                "deploy/grafana/dashboards/02-provider-resilience.json",
                "deploy/grafana/dashboards/03-rate-limit-and-tokens.json",
                "deploy/grafana/dashboards/04-semantic-cache.json"
        );

        for (String relPath : dashboards) {
            Path path = RepoPaths.resolve(relPath);
            assertThat(path).exists();
            JsonNode root = objectMapper.readTree(Files.readString(path));
            assertThat(root.get("title").asText()).isNotBlank();
            assertThat(root.get("panels").isArray()).isTrue();
            assertThat(root.get("panels").size()).isGreaterThanOrEqualTo(3);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void prometheusAndAlertRulesAreValidYaml() throws Exception {
        Yaml yaml = new Yaml();

        Map<String, Object> prom = yaml.load(Files.readString(RepoPaths.resolve("deploy/prometheus.yml")));
        assertThat(prom).containsKeys("global", "rule_files", "scrape_configs");

        Map<String, Object> alerts = yaml.load(Files.readString(RepoPaths.resolve("deploy/alert-rules.yml")));
        List<Map<String, Object>> groups = (List<Map<String, Object>>) alerts.get("groups");
        assertThat(groups).isNotEmpty();
        List<Map<String, Object>> rules = (List<Map<String, Object>>) groups.get(0).get("rules");
        assertThat(rules).hasSizeGreaterThanOrEqualTo(5);

        assertThat(RepoPaths.resolve("server/src/main/resources/logback-spring.xml")).exists();
        assertThat(RepoPaths.resolve("deploy/grafana/provisioning/datasources/prometheus.yml")).exists();
        assertThat(RepoPaths.resolve("deploy/grafana/provisioning/dashboards/dashboards.yml")).exists();
    }
}
