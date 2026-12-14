package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.IntegrationPairing;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface IntegrationPairingRepository extends JpaRepository<IntegrationPairing, Long> {
    Optional<IntegrationPairing> findByTenantIdAndConnectionIdAndPairingTypeAndExternalCode(
            Long tenantId, Long connectionId, IntegrationPairing.PairingType type, String externalCode);
    List<IntegrationPairing> findByTenantIdAndConnectionIdOrderByPairingTypeAscExternalCodeAsc(
            Long tenantId, Long connectionId);
}
