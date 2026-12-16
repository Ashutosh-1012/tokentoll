package com.gateway.llm_gateway.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "providers")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Provider {

    @Id
    @Column(length = 50)
    private String id; // e.g. 'openai', 'anthropic', 'ollama', 'mock'

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false)
    @Builder.Default
    private Integer priority = 1;

    @Column(nullable = false)
    @Builder.Default
    private Boolean enabled = true;

    @Column(name = "base_url", nullable = false, length = 255)
    private String baseUrl;

    @Column(name = "cost_per_1k_input", precision = 10, scale = 6)
    @Builder.Default
    private BigDecimal costPer1kInput = BigDecimal.ZERO;

    @Column(name = "cost_per_1k_output", precision = 10, scale = 6)
    @Builder.Default
    private BigDecimal costPer1kOutput = BigDecimal.ZERO;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
