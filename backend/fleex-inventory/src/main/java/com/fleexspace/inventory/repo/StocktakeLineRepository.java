package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.StocktakeLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface StocktakeLineRepository extends JpaRepository<StocktakeLine, Long> {

    List<StocktakeLine> findByTenantIdAndStocktakeId(Long tenantId, Long stocktakeId);
}
