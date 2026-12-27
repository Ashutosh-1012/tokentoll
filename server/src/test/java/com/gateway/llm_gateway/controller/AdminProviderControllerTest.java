package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.config.ResilienceConfig;
import com.gateway.llm_gateway.entity.Provider;
import com.gateway.llm_gateway.provider.MockProviderService;
import com.gateway.llm_gateway.provider.ProviderHealthChecker;
import com.gateway.llm_gateway.repository.ProviderRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminProviderControllerTest {

    @Mock
    private ProviderRepository providerRepository;

    private AdminProviderController controller;

    @BeforeEach
    void setUp() {
        GatewayProperties props = new GatewayProperties();
        CircuitBreakerRegistry cbRegistry = new ResilienceConfig().circuitBreakerRegistry(props);
        ProviderHealthChecker healthChecker = new ProviderHealthChecker(
                List.of(new MockProviderService()), cbRegistry, props);
        controller = new AdminProviderController(providerRepository, cbRegistry, healthChecker);
    }

    @Test
    @DisplayName("Updates provider enabled flag and priority")
    void updatesProvider() {
        Provider existing = Provider.builder()
                .id("mock").name("Mock Provider").priority(99).enabled(true).baseUrl("internal").build();
        when(providerRepository.findById("mock")).thenReturn(Optional.of(existing));
        when(providerRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AdminProviderController.ProviderUpdateRequest update = new AdminProviderController.ProviderUpdateRequest();
        update.setEnabled(false);
        update.setPriority(50);

        ResponseEntity<?> response = controller.updateProvider("mock", update);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        AdminProviderController.ProviderView view = (AdminProviderController.ProviderView) response.getBody();
        assertNotNull(view);
        assertFalse(view.enabled());
        assertEquals(50, view.priority());
        assertEquals("CLOSED", view.circuitState());
    }

    @Test
    @DisplayName("Returns 404 when provider id does not exist")
    void returns404OnUnknownProvider() {
        when(providerRepository.findById("unknown")).thenReturn(Optional.empty());
        AdminProviderController.ProviderUpdateRequest update = new AdminProviderController.ProviderUpdateRequest();
        update.setEnabled(false);

        ResponseEntity<?> response = controller.updateProvider("unknown", update);
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    @Test
    @DisplayName("Returns 400 when update body is empty")
    void returns400OnEmptyUpdate() {
        ResponseEntity<?> response = controller.updateProvider("mock", new AdminProviderController.ProviderUpdateRequest());
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
    }

    @Test
    @DisplayName("Resets circuit breaker and clears backoff for existing provider")
    void resetsProviderCircuitBreaker() {
        Provider existing = Provider.builder()
                .id("mock").name("Mock Provider").priority(99).enabled(true).baseUrl("internal").build();
        when(providerRepository.findById("mock")).thenReturn(Optional.of(existing));

        ResponseEntity<?> response = controller.resetProviderCircuit("mock");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        AdminProviderController.ProviderView view = (AdminProviderController.ProviderView) response.getBody();
        assertNotNull(view);
        assertEquals("CLOSED", view.circuitState());
    }
}
