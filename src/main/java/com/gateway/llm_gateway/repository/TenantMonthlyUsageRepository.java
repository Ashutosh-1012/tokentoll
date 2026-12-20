package com.gateway.llm_gateway.repository;

import com.gateway.llm_gateway.entity.TenantMonthlyUsage;
import com.gateway.llm_gateway.entity.TenantMonthlyUsageId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface TenantMonthlyUsageRepository extends JpaRepository<TenantMonthlyUsage, TenantMonthlyUsageId> {

    Optional<TenantMonthlyUsage> findByTenantIdAndYearMonth(UUID tenantId, String yearMonth);

    /**
     * Idempotent monotonic upsert used when flushing Redis monthly counters to Postgres.
     * GREATEST() guarantees concurrent gateway instances never overwrite a newer total with an older snapshot.
     */
    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = """
            INSERT INTO tenant_monthly_usage (tenant_id, year_month, tokens_used, updated_at)
            VALUES (:tenantId, :yearMonth, :tokensUsed, NOW())
            ON CONFLICT (tenant_id, year_month)
            DO UPDATE SET tokens_used = GREATEST(tenant_monthly_usage.tokens_used, EXCLUDED.tokens_used),
                          updated_at = NOW()
            """)
    void upsertMaxUsage(@Param("tenantId") UUID tenantId,
                        @Param("yearMonth") String yearMonth,
                        @Param("tokensUsed") long tokensUsed);

    /**
     * Direct additive fallback used only when Redis is unavailable so usage is still recorded.
     */
    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = """
            INSERT INTO tenant_monthly_usage (tenant_id, year_month, tokens_used, updated_at)
            VALUES (:tenantId, :yearMonth, :delta, NOW())
            ON CONFLICT (tenant_id, year_month)
            DO UPDATE SET tokens_used = tenant_monthly_usage.tokens_used + EXCLUDED.tokens_used,
                          updated_at = NOW()
            """)
    void addUsageFallback(@Param("tenantId") UUID tenantId,
                          @Param("yearMonth") String yearMonth,
                          @Param("delta") long delta);
}
