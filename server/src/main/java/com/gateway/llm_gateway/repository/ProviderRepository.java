package com.gateway.llm_gateway.repository;

import com.gateway.llm_gateway.entity.Provider;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ProviderRepository extends JpaRepository<Provider, String> {
    List<Provider> findByEnabledTrueOrderByPriorityAsc();
}
