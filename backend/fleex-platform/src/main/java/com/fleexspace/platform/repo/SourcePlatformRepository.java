package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.SourcePlatform;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SourcePlatformRepository extends JpaRepository<SourcePlatform, Long> {

    Optional<SourcePlatform> findByTenantIdAndCode(Long tenantId, String code);

    boolean existsByTenantIdAndCode(Long tenantId, String code);

    List<SourcePlatform> findByTenantIdAndSourceType(Long tenantId, SourcePlatform.SourceType sourceType);
}
