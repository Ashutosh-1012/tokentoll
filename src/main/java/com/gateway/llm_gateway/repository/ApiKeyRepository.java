package com.gateway.llm_gateway.repository;

import com.gateway.llm_gateway.entity.ApiKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ApiKeyRepository extends JpaRepository<ApiKey, UUID> {

    @Query("SELECT k FROM ApiKey k JOIN FETCH k.tenant WHERE k.keyHash = :keyHash AND k.active = true")
    Optional<ApiKey> findActiveByKeyHashWithTenant(@Param("keyHash") String keyHash);

    List<ApiKey> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    Optional<ApiKey> findByIdAndTenantId(UUID id, UUID tenantId);
}
