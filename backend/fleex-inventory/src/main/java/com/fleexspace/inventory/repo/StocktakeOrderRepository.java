package com.fleexspace.inventory.repo;

import com.fleexspace.inventory.domain.StocktakeOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface StocktakeOrderRepository extends JpaRepository<StocktakeOrder, Long> {

    Optional<StocktakeOrder> findByTenantIdAndId(Long tenantId, Long id);
}
