package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.TransshipmentBox;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TransshipmentBoxRepository extends JpaRepository<TransshipmentBox, Long> {

    List<TransshipmentBox> findByTenantIdAndTransshipmentLineIdOrderByBoxNo(Long tenantId, Long transshipmentLineId);
}
