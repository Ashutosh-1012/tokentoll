package com.gateway.llm_gateway.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.idempotency.IdempotencyService.ClaimResult;
import com.gateway.llm_gateway.idempotency.IdempotencyService.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    private ObjectMapper objectMapper;
    private IdempotencyService service;
    private Tenant tenant;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        GatewayProperties props = new GatewayProperties();
        service = new IdempotencyService(redisTemplate, objectMapper, props);
        tenant = Tenant.builder().id(UUID.randomUUID()).name("acme").rpmLimit(60).tpmLimit(40000).build();
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
    }

    private ChatCompletionRequest req(String content) {
        return ChatCompletionRequest.builder()
                .model("mock-only")
                .messages(List.of(ChatMessage.builder().role("user").content(content).build()))
                .temperature(0.0)
                .build();
    }

    private String hashOf(ChatCompletionRequest request) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(objectMapper.writeValueAsString(request).getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }

    @Test
    void acquiresLockOnFirstRequestScopedByTenant() {
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        ClaimResult result = service.begin(tenant, "order-123", req("hello"));

        assertThat(result.status()).isEqualTo(Status.ACQUIRED);
        assertThat(result.redisKey()).isEqualTo("idem:" + tenant.getId() + ":order-123");
        assertThat(result.clientKey()).isEqualTo("order-123");
    }

    @Test
    void replaysCompletedResponseForMatchingKeyAndPayload() throws Exception {
        ChatCompletionRequest request = req("hello");
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        ChatCompletionResponse saved = ChatCompletionResponse.builder().id("chatcmpl-1").model("mock-only").build();
        IdempotencyService.StoredRecord completed = new IdempotencyService.StoredRecord(
                "COMPLETED", hashOf(request), saved, "mock", "MISS", null, 1);
        when(valueOps.get(anyString())).thenReturn(objectMapper.writeValueAsString(completed));

        ClaimResult replay = service.begin(tenant, "k-1", request);

        assertThat(replay.status()).isEqualTo(Status.REPLAY);
        assertThat(replay.replayedRecord().response().getId()).isEqualTo("chatcmpl-1");
        assertThat(replay.replayedRecord().failovers()).isEqualTo(1);
    }

    @Test
    void rejectsMismatchedPayloadWithMismatchStatus() throws Exception {
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        IdempotencyService.StoredRecord existing = new IdempotencyService.StoredRecord(
                "COMPLETED", "different-hash", ChatCompletionResponse.builder().id("c1").build(),
                "mock", "MISS", null, 0);
        when(valueOps.get(anyString())).thenReturn(objectMapper.writeValueAsString(existing));

        ClaimResult result = service.begin(tenant, "k-dup", req("hello"));

        assertThat(result.status()).isEqualTo(Status.MISMATCH);
    }

    @Test
    void returnsConflictWhenRequestIsInProgress() throws Exception {
        ChatCompletionRequest request = req("hello");
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        IdempotencyService.StoredRecord inProgress = new IdempotencyService.StoredRecord(
                "IN_PROGRESS", hashOf(request), null, null, null, null, 0);
        when(valueOps.get(anyString())).thenReturn(objectMapper.writeValueAsString(inProgress));

        ClaimResult result = service.begin(tenant, "k-prog", request);

        assertThat(result.status()).isEqualTo(Status.CONFLICT);
    }

    @Test
    void failsOpenWhenRedisThrows() {
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RuntimeException("Redis connection refused"));

        ClaimResult result = service.begin(tenant, "k-down", req("hello"));

        assertThat(result.status()).isEqualTo(Status.BYPASS);
    }

    @Test
    void rejectsOverlongOrWhitespaceKeys() {
        assertThatThrownBy(() -> service.begin(tenant, "bad key with spaces", req("hello")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.begin(tenant, "a".repeat(200), req("hello")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void completeStoresRecordWithTtlAndReleaseDeletesKey() {
        ChatCompletionResponse response = ChatCompletionResponse.builder().id("c1").model("mock-only").build();
        service.complete("idem:t:k", "hash", response, "mock", "MISS", null, 0);
        verify(valueOps).set(eq("idem:t:k"), anyString(), eq(Duration.ofSeconds(86400)));

        service.release("idem:t:k");
        verify(redisTemplate).delete("idem:t:k");
    }
}
