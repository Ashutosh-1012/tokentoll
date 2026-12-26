package com.gateway.llm_gateway.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class TenantMonthlyUsageId implements Serializable {
    private UUID tenantId;
    private String yearMonth;
}
