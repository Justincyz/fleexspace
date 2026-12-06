package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.CustomerApiKey;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CustomerApiKeyRepository extends JpaRepository<CustomerApiKey, Long> {

    List<CustomerApiKey> findByTenantIdAndCustomerId(Long tenantId, Long customerId);
}
