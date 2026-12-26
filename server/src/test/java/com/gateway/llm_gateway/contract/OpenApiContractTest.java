package com.gateway.llm_gateway.contract;

import com.gateway.llm_gateway.controller.AdminAnomalyController;
import com.gateway.llm_gateway.controller.AdminCacheController;
import com.gateway.llm_gateway.controller.AdminIncidentController;
import com.gateway.llm_gateway.controller.AdminProviderController;
import com.gateway.llm_gateway.controller.AdminSystemController;
import com.gateway.llm_gateway.controller.AdminTenantController;
import com.gateway.llm_gateway.controller.ChatCompletionController;
import com.gateway.llm_gateway.controller.EmbeddingsController;
import com.gateway.llm_gateway.controller.ModelsController;
import com.gateway.llm_gateway.testutil.RepoPaths;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.yaml.snakeyaml.Yaml;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies implemented Spring MVC controller mappings cover every core path and method
 * defined in docs/openapi.yaml, and validates Kubernetes manifests and Dockerfile security flags.
 */
class OpenApiContractTest {

    @Test
    @SuppressWarnings("unchecked")
    void implementedControllersMatchCoreOpenApiPaths() throws Exception {
        Yaml yaml = new Yaml();
        Map<String, Object> spec = yaml.load(Files.readString(RepoPaths.resolve("docs/openapi.yaml")));
        Map<String, Map<String, Object>> paths = (Map<String, Map<String, Object>>) spec.get("paths");
        assertThat(paths).isNotEmpty();

        Set<String> mappedRoutes = collectControllerRoutes(List.of(
                ChatCompletionController.class,
                EmbeddingsController.class,
                ModelsController.class,
                AdminTenantController.class,
                AdminProviderController.class,
                AdminSystemController.class,
                AdminCacheController.class,
                AdminIncidentController.class,
                AdminAnomalyController.class
        ));

        // 100% of operations documented in docs/openapi.yaml (25 / 25)
        List<String> requiredOperations = List.of(
                "POST /v1/chat/completions",
                "POST /v1/embeddings",
                "GET /v1/models",
                "POST /admin/tenants",
                "GET /admin/tenants",
                "GET /admin/tenants/{tenantId}",
                "PATCH /admin/tenants/{tenantId}",
                "GET /admin/tenants/{tenantId}/usage",
                "POST /admin/tenants/{tenantId}/keys",
                "GET /admin/tenants/{tenantId}/keys",
                "DELETE /admin/tenants/{tenantId}/keys/{keyId}",
                "GET /admin/providers",
                "PATCH /admin/providers/{providerId}",
                "POST /admin/providers/{providerId}/reset",
                "GET /admin/system/info",
                "GET /admin/usage/summary",
                "GET /admin/health/providers",
                "DELETE /admin/cache",
                "GET /admin/cache/stats",
                "POST /admin/incidents/analyze",
                "POST /admin/incidents/ask",
                "POST /admin/incidents/digests/run",
                "GET /admin/anomalies",
                "DELETE /admin/anomalies",
                "POST /admin/anomalies/simulate"
        );

        for (String op : requiredOperations) {
            String[] parts = op.split(" ");
            String method = parts[0].toLowerCase();
            String path = parts[1];
            assertThat(paths).containsKey(path);
            assertThat(paths.get(path)).containsKey(method);
            assertThat(mappedRoutes).contains(op);
        }
    }

    @Test
    void dockerfileAndK8sManifestsEnforceNonRootHardening() throws Exception {
        String dockerfile = Files.readString(RepoPaths.resolve("server/Dockerfile"));
        assertThat(dockerfile).contains("FROM eclipse-temurin:21-jdk-alpine AS build");
        assertThat(dockerfile).contains("USER 10001:10001");
        assertThat(dockerfile).contains("HEALTHCHECK");

        String deployment = Files.readString(RepoPaths.resolve("deploy/k8s/deployment.yaml"));
        assertThat(deployment).contains("runAsNonRoot: true");
        assertThat(deployment).contains("readOnlyRootFilesystem: true");
        assertThat(deployment).contains("allowPrivilegeEscalation: false");
        assertThat(deployment).contains("terminationGracePeriodSeconds: 45");
        assertThat(deployment).contains("readinessProbe:");
        assertThat(deployment).contains("livenessProbe:");
        assertThat(deployment).contains("startupProbe:");

        assertThat(RepoPaths.resolve("deploy/k8s/networkpolicy.yaml")).exists();
        assertThat(RepoPaths.resolve(".env.example")).exists();
        assertThat(RepoPaths.resolve(".github/workflows/ci.yml")).exists();
    }

    private Set<String> collectControllerRoutes(List<Class<?>> controllers) {
        Set<String> routes = new HashSet<>();
        for (Class<?> controller : controllers) {
            RequestMapping classMapping = controller.getAnnotation(RequestMapping.class);
            String base = (classMapping != null && classMapping.value().length > 0)
                    ? classMapping.value()[0]
                    : "";
            for (Method m : controller.getDeclaredMethods()) {
                addRoute(routes, "POST", base, m.getAnnotation(PostMapping.class) != null ? m.getAnnotation(PostMapping.class).value() : null, m.isAnnotationPresent(PostMapping.class));
                addRoute(routes, "GET", base, m.getAnnotation(GetMapping.class) != null ? m.getAnnotation(GetMapping.class).value() : null, m.isAnnotationPresent(GetMapping.class));
                addRoute(routes, "PATCH", base, m.getAnnotation(PatchMapping.class) != null ? m.getAnnotation(PatchMapping.class).value() : null, m.isAnnotationPresent(PatchMapping.class));
                addRoute(routes, "DELETE", base, m.getAnnotation(DeleteMapping.class) != null ? m.getAnnotation(DeleteMapping.class).value() : null, m.isAnnotationPresent(DeleteMapping.class));
            }
        }
        return routes;
    }

    private void addRoute(Set<String> out, String httpMethod, String base, String[] values, boolean present) {
        if (!present) {
            return;
        }
        if (values == null || values.length == 0) {
            out.add(httpMethod + " " + normalizePath(base));
            return;
        }
        for (String sub : values) {
            out.add(httpMethod + " " + normalizePath(base + sub));
        }
    }

    private String normalizePath(String p) {
        if (p.length() > 1 && p.endsWith("/")) {
            return p.substring(0, p.length() - 1);
        }
        return p;
    }
}
