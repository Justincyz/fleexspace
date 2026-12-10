package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.ExchangeRate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExchangeRateRepository extends JpaRepository<ExchangeRate, Long> {

    Optional<ExchangeRate> findByTenantIdAndFromCurrencyAndToCurrency(Long tenantId, String from, String to);

    Optional<ExchangeRate> findByTenantIdAndId(Long tenantId, Long id);

    List<ExchangeRate> findByTenantId(Long tenantId);
}
