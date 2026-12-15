package com.fleexspace.integration.repo;

import com.fleexspace.integration.domain.PlatformSyncRun;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PlatformSyncRunRepository extends JpaRepository<PlatformSyncRun, Long> {
    java.util.List<PlatformSyncRun> findByTenantIdAndPlatformConnectionIdOrderByIdDesc(Long tenantId, Long platformConnectionId);
}
