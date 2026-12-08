package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.ExceptionParcelAction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ExceptionParcelActionRepository extends JpaRepository<ExceptionParcelAction, Long> {

    List<ExceptionParcelAction> findByTenantIdAndParcelIdOrderByIdAsc(Long tenantId, Long parcelId);
}
