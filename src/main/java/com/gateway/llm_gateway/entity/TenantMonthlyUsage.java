package com.gateway.llm_gateway.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "tenant_monthly_usage")
@IdClass(TenantMonthlyUsageId.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TenantMonthlyUsage {

    @Id
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Id
    @Column(name = "year_month", nullable = false, length = 6)
    private String yearMonth;

    @Column(name = "tokens_used", nullable = false)
    @Builder.Default
    private Long tokensUsed = 0L;

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private Instant updatedAt = Instant.now();
}
