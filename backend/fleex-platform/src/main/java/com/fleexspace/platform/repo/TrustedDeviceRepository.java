package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.TrustedDevice;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface TrustedDeviceRepository extends JpaRepository<TrustedDevice, Long> {

    Optional<TrustedDevice> findByTenantIdAndAccountIdAndDeviceId(Long tenantId, Long accountId, String deviceId);

    boolean existsByTenantIdAndAccountIdAndDeviceId(Long tenantId, Long accountId, String deviceId);
}
