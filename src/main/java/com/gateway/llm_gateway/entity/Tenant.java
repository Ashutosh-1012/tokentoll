package com.gateway.llm_gateway.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "tenants")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Tenant {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true, length = 100)
    private String name;

    @Column(nullable = false, length = 50)
    @Builder.Default
    private String plan = "standard";

    @Column(name = "rpm_limit", nullable = false)
    @Builder.Default
    private Integer rpmLimit = 60;

    @Column(name = "tpm_limit", nullable = false)
    @Builder.Default
    private Integer tpmLimit = 40000;

    @Column(name = "monthly_token_budget", nullable = false)
    @Builder.Default
    private Long monthlyTokenBudget = 1000000L;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
