package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.ForecastPoolLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ForecastPoolLineRepository extends JpaRepository<ForecastPoolLine, Long> {
    List<ForecastPoolLine> findByTenantIdAndForecastPoolEntryIdOrderByIdAsc(
            Long tenantId, Long forecastPoolEntryId);
}
